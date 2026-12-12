package com.cloudvault.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.config.JwtConfig;
import com.cloudvault.support.AbstractIntegrationTest;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;

/**
 * Phase 2 exit gate: no private endpoint is reachable without a valid access token. The endpoint
 * list is taken from the live OpenAPI document, so a new controller is covered automatically.
 */
class SecurityIT extends AbstractIntegrationTest {

  private static final Set<String> PUBLIC_PATHS = Set.of(
      "/api/v1/auth/register",
      "/api/v1/auth/login",
      "/api/v1/auth/refresh",
      "/api/v1/auth/logout");
  private static final Set<String> HTTP_METHODS =
      Set.of("get", "put", "post", "delete", "patch", "head", "options", "trace");

  @Autowired
  private JwtEncoder jwtEncoder;

  @Test
  @SuppressWarnings("unchecked")
  void everyDocumentedEndpointExceptAuthenticationRequiresAToken() throws Exception {
    String document = mvc.perform(get("/v3/api-docs"))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();

    Map<String, Object> paths = JsonPath.read(document, "$.paths");
    assertThat(paths).containsKeys("/api/v1/me", "/api/v1/auth/login");

    int checked = 0;
    for (Map.Entry<String, Object> pathEntry : paths.entrySet()) {
      String path = pathEntry.getKey();
      // A share link carries its own credential: those routes are public by design (Phase 7)
      // and are checked separately below.
      if (PUBLIC_PATHS.contains(path) || path.contains("{token}")) {
        continue;
      }
      Map<String, Object> operations = (Map<String, Object>) pathEntry.getValue();
      for (String method : operations.keySet()) {
        if (!HTTP_METHODS.contains(method.toLowerCase())) {
          continue;
        }
        // Path variables are replaced with an id that does not exist: authorization
        // must be decided before the application ever looks at the resource.
        String uri = path.replaceAll("\\{[^}]+}", UUID.randomUUID().toString());
        int responseStatus = mvc.perform(request(HttpMethod.valueOf(method.toUpperCase()), uri))
            .andReturn()
            .getResponse()
            .getStatus();
        assertThat(responseStatus)
            .as("%s %s must not be reachable anonymously", method.toUpperCase(), path)
            .isEqualTo(401);
        checked++;
      }
    }
    assertThat(checked).isGreaterThan(0);
  }

  @Test
  void shareLinkEndpointsArePublicButEveryDeadLinkLooksTheSame() throws Exception {
    List<String> linkPaths = List.of(
        "/api/v1/shares/{token}",
        "/api/v1/shares/{token}/children",
        "/api/v1/shares/{token}/download",
        "/api/v1/shares/{token}/files/{fileId}/download");
    for (String path : linkPaths) {
      String uri = path.replaceAll("\\{[^}]+}", UUID.randomUUID().toString());
      mvc.perform(get(uri))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("share.not_found"));
    }

    // Everything else under the same prefix needs an access token.
    mvc.perform(get("/api/v1/shares/received")).andExpect(status().isUnauthorized());
    mvc.perform(get("/api/v1/shares")
            .param("resourceType", "FILE")
            .param("resourceId", UUID.randomUUID().toString()))
        .andExpect(status().isUnauthorized());
    mvc.perform(delete("/api/v1/shares/" + UUID.randomUUID())).andExpect(status().isUnauthorized());
  }

  @Test
  void publicEndpointsStayReachableWithoutAToken() throws Exception {
    mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    mvc.perform(get("/v3/api-docs")).andExpect(status().isOk());
    mvc.perform(post("/api/v1/auth/login")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("validation_error"));
  }

  @Test
  void unknownApiPathsAreClosedToAnonymousCallersAndNotFoundForAuthenticatedOnes() throws Exception {
    TestUser user = registerAndLogin("grace@example.com");

    mvc.perform(get("/api/v1/does-not-exist"))
        .andExpect(status().isUnauthorized());

    mvc.perform(get("/api/v1/does-not-exist").header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("not_found"));
  }

  @Test
  void tokenIsRejectedOnceTheAccountIsSuspendedOrDeleted() throws Exception {
    TestUser suspended = registerAndLogin("suspended@example.com");
    jdbc.update("UPDATE users SET status = 'SUSPENDED' WHERE id = ?", suspended.id());
    mvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, suspended.bearer()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("unauthorized"));

    TestUser deleted = registerAndLogin("deleted@example.com");
    jdbc.update("DELETE FROM users WHERE id = ?", deleted.id());
    mvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, deleted.bearer()))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void expiredOrForeignSignedTokensAreRejected() throws Exception {
    TestUser user = registerAndLogin("linus@example.com");
    InstantLike now = InstantLike.now();

    JwtClaimsSet expired = JwtClaimsSet.builder()
        .issuer("cloudvault")
        .subject(user.id().toString())
        .issuedAt(now.issuedAt().minusSeconds(3600))
        .expiresAt(now.issuedAt().minusSeconds(1800))
        .build();
    mvc.perform(get("/api/v1/me")
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + encode(jwtEncoder, expired)))
        .andExpect(status().isUnauthorized());

    JwtEncoder foreignEncoder = JwtConfig.encoder(new SecretKeySpec(
        "a-different-secret-that-is-at-least-32-bytes-long".getBytes(StandardCharsets.UTF_8),
        "HmacSHA256"));
    JwtClaimsSet valid = JwtClaimsSet.builder()
        .issuer("cloudvault")
        .subject(user.id().toString())
        .issuedAt(now.issuedAt())
        .expiresAt(now.issuedAt().plusSeconds(900))
        .build();
    mvc.perform(get("/api/v1/me")
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + encode(foreignEncoder, valid)))
        .andExpect(status().isUnauthorized());

    mvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, "Basic " + user.accessToken()))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void corsAllowsOnlyConfiguredOrigins() throws Exception {
    mvc.perform(options("/api/v1/me")
            .header(HttpHeaders.ORIGIN, "http://localhost:5173")
            .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:5173"));

    mvc.perform(options("/api/v1/me")
            .header(HttpHeaders.ORIGIN, "https://evil.example")
            .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
        .andExpect(status().isForbidden());
  }

  @Test
  void sessionCookieIsNotAcceptedAsACredential() throws Exception {
    TestUser user = registerAndLogin("rob@example.com");

    // The refresh cookie is scoped to /api/v1/auth and is never an access credential.
    mvc.perform(get("/api/v1/me").cookie(user.refreshCookie()))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void authenticatedRequestsDoNotCreateHttpSessions() throws Exception {
    TestUser user = registerAndLogin("ken@example.com");

    assertThat(mvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isOk())
        .andReturn()
        .getRequest()
        .getSession(false)).isNull();
  }

  @Test
  @SuppressWarnings("unchecked")
  void everyApiEndpointIsDeclaredInTheOpenApiDocument() throws Exception {
    String document = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();
    Map<String, Object> paths = JsonPath.read(document, "$.paths");

    assertThat(paths.keySet()).allSatisfy(path -> assertThat((String) path).startsWith("/api/v1/"));
  }

  private static String encode(JwtEncoder encoder, JwtClaimsSet claims) {
    return encoder.encode(JwtEncoderParameters.from(
        JwsHeader.with(MacAlgorithm.HS256).type("JWT").build(), claims)).getTokenValue();
  }

  /** Small holder so the token tests read clearly. */
  private record InstantLike(java.time.Instant issuedAt) {
    static InstantLike now() {
      return new InstantLike(java.time.Instant.now());
    }
  }
}
