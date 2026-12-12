package com.cloudvault.ratelimit;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractStorageRedisIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;

/** Upload endpoints have their own rate-limit budget, separate from the general API budget. */
@TestPropertySource(properties = {
    "cloudvault.rate-limit.enabled=true",
    "cloudvault.rate-limit.upload.limit=2",
    // An hour, so the window cannot end between two requests of this test.
    "cloudvault.rate-limit.upload.window=1h",
    "cloudvault.rate-limit.upload-part.limit=100",
    "cloudvault.rate-limit.api.limit=100",
    "cloudvault.rate-limit.auth.limit=100"
})
class UploadRateLimitIT extends AbstractStorageRedisIntegrationTest {

  @Test
  void uploadSessionsHaveTheirOwnBudget() throws Exception {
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
