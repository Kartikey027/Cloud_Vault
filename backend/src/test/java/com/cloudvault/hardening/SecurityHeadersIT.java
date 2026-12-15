package com.cloudvault.hardening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractIntegrationTest;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.ResultMatcher;

/**
 * Every response — success or problem, authenticated or not — carries the headers that keep it
 * from being framed, sniffed or used as a referrer, and the metrics endpoint is not public.
 */
class SecurityHeadersIT extends AbstractIntegrationTest {

  @Test
  void successfulResponsesCarryTheSecurityHeaders() throws Exception {
    TestUser user = registerAndLogin("headers@example.com");
    for (String uri : List.of("/actuator/health", "/v3/api-docs", "/api/v1/me")) {
      mvc.perform(get(uri).header(HttpHeaders.AUTHORIZATION, user.bearer()))
          .andExpect(status().isOk())
          .andExpect(securityHeaders());
    }
  }

  @Test
  void problemResponsesCarryThemToo() throws Exception {
    TestUser user = registerAndLogin("problems@example.com");

    mvc.perform(get("/api/v1/me"))
        .andExpect(status().isUnauthorized())
        .andExpect(securityHeaders());
    mvc.perform(get("/api/v1/does-not-exist").header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isNotFound())
        .andExpect(securityHeaders());
    // A link that does not exist answers 404 for an anonymous caller.
    mvc.perform(get("/api/v1/shares/" + "a".repeat(43)))
        .andExpect(status().isNotFound())
        .andExpect(securityHeaders());
    mvc.perform(get("/actuator/prometheus"))
        .andExpect(status().isUnauthorized())
        .andExpect(securityHeaders());
  }

  @Test
  void theMetricsEndpointNeedsAnAccessToken() throws Exception {
    TestUser user = registerAndLogin("metrics@example.com");

    mvc.perform(get("/actuator/prometheus")).andExpect(status().isUnauthorized());

    String body = mvc.perform(get("/actuator/prometheus")
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
    assertThat(body).contains("cloudvault_jobs_unfinished");
  }

  private static ResultMatcher securityHeaders() {
    return result -> {
      var response = result.getResponse();
      assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
      assertThat(response.getHeader("X-Frame-Options")).isEqualTo("DENY");
      assertThat(response.getHeader("Referrer-Policy")).isEqualTo("no-referrer");
      assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
    };
  }
}
