package com.cloudvault.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractStorageIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;

/**
 * Redis is unreachable for the whole class. Every feature that uses it must degrade instead of
 * failing: the cache falls back to PostgreSQL, the rate limiter fails open, and upload hints are
 * simply absent.
 */
@TestPropertySource(properties = {
    "cloudvault.cache.enabled=true",
    "cloudvault.cache.listing-ttl=60s",
    "cloudvault.rate-limit.enabled=true",
    "cloudvault.rate-limit.api.limit=1",
    "cloudvault.rate-limit.auth.limit=1",
    "cloudvault.upload.coordination-enabled=true",
    "spring.data.redis.host=127.0.0.1",
    "spring.data.redis.port=1",
    "spring.data.redis.timeout=200ms",
    "spring.data.redis.connect-timeout=200ms"
})
class RedisOutageIT extends AbstractStorageIntegrationTest {

  private static final String ROOT = "/api/v1/folders/root/children";

  @Test
  void listingsFallBackToPostgresql() throws Exception {
    TestUser user = registerAndLogin("outage@example.com");
    assertThat(itemLabels(getJson(user, ROOT))).isEmpty();
    assertThat(itemLabels(getJson(user, ROOT))).isEmpty();

    createFolder(user, "Docs", null);

    // No stale page is possible: nothing was cached, so the new folder is visible at once.
    assertThat(itemLabels(getJson(user, ROOT))).containsExactly("FOLDER:Docs");
    assertThat(itemLabels(getJson(user, "/api/v1/search?q=docs")))
        .containsExactly("FOLDER:Docs");
  }

  @Test
  void rateLimitingFailsOpen() throws Exception {
    TestUser user = registerAndLogin("outage-limit@example.com");
    // The configured limit is one request per window; an outage must not turn into a denial.
    for (int attempt = 0; attempt < 5; attempt++) {
      mvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, user.bearer()))
          .andExpect(status().isOk());
    }
    // Sign-in stays limited by real authentication, not by the limiter.
    mvc.perform(post("/api/v1/auth/login")
            .contentType(MediaType.APPLICATION_JSON)
            .content(jsonBody(body("email", "outage-limit@example.com", "password", "wrong"))))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("auth.invalid_credentials"));
  }

  @Test
  void uploadsWorkWithoutCoordinationKeys() throws Exception {
    TestUser user = registerAndLogin("outage-upload@example.com");
    byte[] content = randomContent(2048, 1);
    UUID sessionId = createSession(user, "outage.bin", null, content.length);

    putPart(user, sessionId, 1, content).andExpect(status().isOk());
    getSession(user, sessionId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.parts.length()").value(1))
        .andExpect(jsonPath("$.progressBytes").value(0))
        .andExpect(jsonPath("$.lastActivityAt").doesNotExist());

    completeUpload(user, sessionId).andExpect(status().isOk());
    assertThat(usedBytes(user.id())).isEqualTo(content.length);
  }

  @Test
  void healthStaysUp() throws Exception {
    mvc.perform(get("/actuator/health"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UP"));
  }
}
