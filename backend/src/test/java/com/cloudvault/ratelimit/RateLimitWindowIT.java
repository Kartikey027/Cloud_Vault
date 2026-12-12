package com.cloudvault.ratelimit;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractRedisIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;

/** The fixed window rolls over: once it ends, the caller gets a fresh budget. */
@TestPropertySource(properties = {
    "cloudvault.rate-limit.enabled=true",
    "cloudvault.rate-limit.api.limit=1",
    "cloudvault.rate-limit.api.window=1s",
    "cloudvault.rate-limit.auth.limit=100"
})
class RateLimitWindowIT extends AbstractRedisIntegrationTest {

  @Test
  void theWindowRollsOver() throws Exception {
    TestUser user = registerAndLogin("window@example.com");
    // Start near the beginning of a window so the two requests below cannot straddle its end.
    long intoWindow = System.currentTimeMillis() % 1000;
    if (intoWindow > 700) {
      Thread.sleep(1000 - intoWindow);
    }

    mvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isOk());
    mvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isTooManyRequests())
        .andExpect(jsonPath("$.code").value("rate_limited"));

    Thread.sleep(1100);

    mvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isOk());
  }
}
