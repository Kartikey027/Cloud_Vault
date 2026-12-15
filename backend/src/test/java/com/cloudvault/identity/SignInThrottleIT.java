package com.cloudvault.identity;

import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Failed sign-in attempts are counted per e-mail address and source address. The window is an hour
 * so that it cannot end between two requests of the same test.
 */
@TestPropertySource(properties = {
    "cloudvault.security.sign-in-throttle.enabled=true",
    "cloudvault.security.sign-in-throttle.max-failures=3",
    "cloudvault.security.sign-in-throttle.window=1h"
})
class SignInThrottleIT extends AbstractIntegrationTest {

  private static final String WRONG = "this is not the password";

  @Test
  void refusesFurtherAttemptsAfterTooManyFailures() throws Exception {
    register("ada@example.com", PASSWORD);
    for (int attempt = 0; attempt < 3; attempt++) {
      signIn("ada@example.com", WRONG)
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.code").value("auth.invalid_credentials"));
    }

    // The right password does not open the door while the caller is locked out.
    signIn("ada@example.com", PASSWORD)
        .andExpect(status().isTooManyRequests())
        .andExpect(jsonPath("$.code").value("auth.too_many_attempts"))
        .andExpect(header().string(HttpHeaders.RETRY_AFTER, matchesPattern("[1-9][0-9]*")));
  }

  @Test
  void anUnknownAddressIsThrottledExactlyLikeAKnownOne() throws Exception {
    for (int attempt = 0; attempt < 3; attempt++) {
      signIn("nobody@example.com", WRONG).andExpect(status().isUnauthorized());
    }
    signIn("nobody@example.com", WRONG)
        .andExpect(status().isTooManyRequests())
        .andExpect(jsonPath("$.code").value("auth.too_many_attempts"));
  }

  @Test
  void anotherAddressAndAnotherAccountAreNotAffected() throws Exception {
    register("grace@example.com", PASSWORD);
    register("linus@example.com", PASSWORD);
    for (int attempt = 0; attempt < 3; attempt++) {
      signIn("grace@example.com", WRONG).andExpect(status().isUnauthorized());
    }
    signIn("grace@example.com", PASSWORD).andExpect(status().isTooManyRequests());

    signIn("grace@example.com", PASSWORD, "198.51.100.4").andExpect(status().isOk());
    signIn("linus@example.com", PASSWORD).andExpect(status().isOk());
  }

  @Test
  void aSuccessfulSignInResetsTheCount() throws Exception {
    register("rob@example.com", PASSWORD);
    signIn("rob@example.com", WRONG).andExpect(status().isUnauthorized());
    signIn("rob@example.com", WRONG).andExpect(status().isUnauthorized());
    signIn("rob@example.com", PASSWORD).andExpect(status().isOk());

    for (int attempt = 0; attempt < 3; attempt++) {
      signIn("rob@example.com", WRONG)
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.code").value("auth.invalid_credentials"));
    }
    signIn("rob@example.com", PASSWORD).andExpect(status().isTooManyRequests());
  }

  private ResultActions signIn(String email, String password) throws Exception {
    return signIn(email, password, null);
  }

  private ResultActions signIn(String email, String password, String remoteAddress)
      throws Exception {
    MockHttpServletRequestBuilder request = post("/api/v1/auth/login")
        .contentType(JSON)
        .content(jsonBody(body("email", email, "password", password)));
    if (remoteAddress != null) {
      request.with(servletRequest -> {
        servletRequest.setRemoteAddr(remoteAddress);
        return servletRequest;
      });
    }
    return mvc.perform(request);
  }
}
