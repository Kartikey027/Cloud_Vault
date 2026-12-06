package com.cloudvault.ratelimit;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractRedisIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;

/**
 * Sign-in attempts are limited by remote address, so a password-guessing client is slowed down
 * before it can reach the password check. A caller that already has a token is unaffected.
 */
@TestPropertySource(properties = {
    "cloudvault.rate-limit.enabled=true",
    "cloudvault.rate-limit.auth.limit=3",
    // An hour, so the window cannot end between two attempts of this test.
    "cloudvault.rate-limit.auth.window=1h",
    "cloudvault.rate-limit.api.limit=100"
})
class AuthRateLimitIT extends AbstractRedisIntegrationTest {

  @Test
  void signInAttemptsAreLimitedByAddress() throws Exception {
    register("auth@example.com", PASSWORD);
    TestUser user = login("auth@example.com", PASSWORD);
    // Third attempt: wrong password, still answered normally.
    mvc.perform(post("/api/v1/auth/login")
            .contentType(MediaType.APPLICATION_JSON)
            .content(jsonBody(body("email", "auth@example.com", "password", "not the password"))))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("auth.invalid_credentials"));

    // Fourth attempt from the same address: rejected by the limiter.
    mvc.perform(post("/api/v1/auth/login")
            .contentType(MediaType.APPLICATION_JSON)
            .content(jsonBody(body("email", "auth@example.com", "password", PASSWORD))))
        .andExpect(status().isTooManyRequests())
        .andExpect(jsonPath("$.code").value("rate_limited"));

    mvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isOk());
  }
}
