package com.cloudvault.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

/** Which policy applies to which request. */
class RateLimitInterceptorTest {

  @Test
  void mapsRequestsToTheirPolicy() {
    assertThat(scope("POST", "/api/v1/auth/login")).isEqualTo("auth");
    assertThat(scope("POST", "/api/v1/auth/register")).isEqualTo("auth");
    assertThat(scope("POST", "/api/v1/uploads")).isEqualTo("upload");
    assertThat(scope("POST", "/api/v1/uploads/8f1c/parts/3/presign")).isEqualTo("upload");
    assertThat(scope("POST", "/api/v1/uploads/8f1c/complete")).isEqualTo("upload");
    assertThat(scope("PUT", "/api/v1/uploads/8f1c/parts/3")).isEqualTo("upload-part");
    assertThat(scope("GET", "/api/v1/uploads/8f1c")).isEqualTo("upload");
    assertThat(scope("GET", "/api/v1/me")).isEqualTo("api");
    assertThat(scope("GET", "/api/v1/folders/root/children")).isEqualTo("api");
    assertThat(scope("POST", "/api/v1/shares")).isEqualTo("api");
    assertThat(scope("GET", "/api/v1/shares/received")).isEqualTo("api");
    // No security context in this test, so these are anonymous link calls.
    assertThat(scope("GET", "/api/v1/shares/" + "a".repeat(43))).isEqualTo("share-link");
    assertThat(scope("GET", "/api/v1/shares/" + "a".repeat(43) + "/download")).isEqualTo("share-link");
  }

  @Test
  void leavesNonApiRequestsAlone() {
    assertThat(scope("GET", "/actuator/health")).isNull();
    assertThat(scope("GET", "/v3/api-docs")).isNull();
    assertThat(scope("GET", "/swagger-ui/index.html")).isNull();
  }

  private static String scope(String method, String uri) {
    MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
    return RateLimitInterceptor.scopeFor(request);
  }
}
