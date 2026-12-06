package com.cloudvault.upload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractStorageRedisIntegrationTest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;

/**
 * Upload coordination keys are short-lived hints. They make activity visible across instances and
 * to future workers; nothing depends on them, and losing them costs nothing.
 */
@TestPropertySource(properties = {
    "cloudvault.upload.coordination-enabled=true",
    "cloudvault.cache.enabled=true",
    "cloudvault.cache.listing-ttl=60s",
    "cloudvault.rate-limit.enabled=true",
    "cloudvault.rate-limit.upload.limit=2",
    "cloudvault.rate-limit.upload.window=1m",
    "cloudvault.rate-limit.upload-part.limit=100",
    "cloudvault.rate-limit.api.limit=100",
    "cloudvault.rate-limit.auth.limit=100"
})
class UploadCoordinationIT extends AbstractStorageRedisIntegrationTest {

  private static final int MIB = 1024 * 1024;

  @Test
  void recordsActivityHintsWithAShortTtl() throws Exception {
    TestUser user = registerAndLogin("coord@example.com");
    byte[] content = randomContent(4096, 1);
    Instant before = Instant.now();
    UUID sessionId = createSession(user, "hinted.bin", null, content.length);

    String coordKey = "cv:upload:" + sessionId + ":coord";
    String progressKey = "cv:upload:" + sessionId + ":progress";
    assertThat(keys("cv:upload:" + sessionId + ":*"))
        .containsExactlyInAnyOrder(coordKey, progressKey);
    assertThat(ttl(coordKey)).isBetween(1L, 600L);
    assertThat(ttl(progressKey)).isBetween(1L, 600L);

    putPart(user, sessionId, 1, content).andExpect(status().isOk());

    Map<Object, Object> coord = redis.opsForHash().entries(coordKey);
    assertThat(coord.get("lastPart")).isEqualTo("1");
    assertThat((String) coord.get("storageUploadId")).isNotBlank();
    assertThat(Instant.parse((String) coord.get("lastActivityAt"))).isAfter(before);
    assertThat(redis.opsForValue().get(progressKey)).isEqualTo("4096");

    getSession(user, sessionId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.parts.length()").value(1))
        .andExpect(jsonPath("$.progressBytes").value(4096))
        .andExpect(jsonPath("$.lastActivityAt").isNotEmpty());
  }

  @Test
  void hintsCanBeLostAtAnyTimeWithoutAffectingTheUpload() throws Exception {
    TestUser user = registerAndLogin("lost-hints@example.com");
    setQuota(user.id(), 8L * MIB);
    byte[] first = randomContent(5 * MIB, 2);
    byte[] second = randomContent(1024, 3);
    UUID sessionId = createSession(user, "resilient.bin", null, first.length + second.length);
    putPart(user, sessionId, 1, first).andExpect(status().isOk());

    // Eviction, a restart or another instance losing its view of the session.
    redis.delete(List.of(
        "cv:upload:" + sessionId + ":coord", "cv:upload:" + sessionId + ":progress"));

    // The stored parts come from the object store, not from the hints.
    getSession(user, sessionId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.parts.length()").value(1))
        .andExpect(jsonPath("$.progressBytes").value(0))
        .andExpect(jsonPath("$.lastActivityAt").doesNotExist());

    // The next activity rebuilds the hints.
    putPart(user, sessionId, 2, second).andExpect(status().isOk());
    assertThat(keys("cv:upload:" + sessionId + ":*")).hasSize(2);
    assertThat(redis.opsForValue().get("cv:upload:" + sessionId + ":progress"))
        .isEqualTo(String.valueOf(first.length + second.length));

    completeUpload(user, sessionId).andExpect(status().isOk());
    assertThat(keys("cv:upload:" + sessionId + ":*")).isEmpty();
  }

  @Test
  void abortedAndExpiredSessionsLeaveNoHintsBehind() throws Exception {
    TestUser user = registerAndLogin("cleanup@example.com");
    UUID aborted = createSession(user, "aborted.bin", null, 1024);
    UUID expired = createSession(user, "expired.bin", null, 1024);
    assertThat(keys("cv:upload:*")).hasSize(4);

    abortUpload(user, aborted).andExpect(status().isNoContent());
    assertThat(keys("cv:upload:" + aborted + ":*")).isEmpty();

    makeSessionStale(expired);
    getSession(user, expired).andExpect(status().isOk()).andExpect(jsonPath("$.state").value("EXPIRED"));
    assertThat(keys("cv:upload:" + expired + ":*")).isEmpty();
  }

  @Test
  void completingAnUploadInvalidatesCachedListings() throws Exception {
    TestUser user = registerAndLogin("invalidate@example.com");
    UUID folderId = createFolder(user, "Docs", null);
    String root = "/api/v1/folders/root/children";
    String children = "/api/v1/folders/" + folderId + "/children";
    assertThat(itemLabels(getJson(user, root))).containsExactly("FOLDER:Docs");
    assertThat(itemLabels(getJson(user, children))).isEmpty();

    uploadFile(user, "notes.txt", folderId, randomContent(1024, 4));

    // The file was created by the upload pipeline, so its listings are invalidated too.
    assertThat(itemLabels(getJson(user, children))).containsExactly("FILE:notes.txt");
    assertThat(itemLabels(getJson(user, root))).containsExactly("FOLDER:Docs");
  }

  @Test
  void uploadSessionsHaveTheirOwnRateLimitBudget() throws Exception {
    TestUser user = registerAndLogin("upload-limit@example.com");
    createSession(user, "one.bin", null, 1024);
    createSession(user, "two.bin", null, 1024);

    startUpload(user, body("fileName", "three.bin", "size", 1024L))
        .andExpect(status().isTooManyRequests())
        .andExpect(jsonPath("$.code").value("rate_limited"));

    // The general API budget is untouched.
    mvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isOk());
  }
}
