package com.cloudvault.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractIntegrationTest;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

/** Phase 2 exit gate: registration, sign-in, refresh rotation, sign-out and /me. */
class AuthIT extends AbstractIntegrationTest {

  private static final String EMAIL = "ada@example.com";

  @Test
  void registrationReturnsNormalisedProfileAndQuota() throws Exception {
    mvc.perform(post("/api/v1/auth/register")
            .contentType(MediaType.APPLICATION_JSON)
            .content(jsonBody(body("email", "  Ada@Example.COM ", "password", PASSWORD, "displayName", "  Ada  "))))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.id").isNotEmpty())
        .andExpect(jsonPath("$.email").value(EMAIL))
        .andExpect(jsonPath("$.displayName").value("Ada"))
        .andExpect(jsonPath("$.status").value("ACTIVE"))
        .andExpect(jsonPath("$.createdAt").isNotEmpty())
        .andExpect(jsonPath("$.quota.quotaBytes").value(1048576))
        .andExpect(jsonPath("$.quota.usedBytes").value(0))
        .andExpect(jsonPath("$.quota.reservedBytes").value(0))
        .andExpect(jsonPath("$.quota.availableBytes").value(1048576));
  }

  @Test
  void registrationRejectsDuplicateEmailRegardlessOfCase() throws Exception {
    register(EMAIL, PASSWORD);

    mvc.perform(post("/api/v1/auth/register")
            .contentType(MediaType.APPLICATION_JSON)
            .content(jsonBody(body("email", "ADA@Example.com", "password", PASSWORD))))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("auth.email_taken"));
  }

  @Test
  void registrationRejectsWeakAndOversizedPasswords() throws Exception {
    mvc.perform(post("/api/v1/auth/register")
            .contentType(MediaType.APPLICATION_JSON)
            .content(jsonBody(body("email", EMAIL, "password", "short"))))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("validation_error"))
        .andExpect(jsonPath("$.errors[0].field").value("password"));

    mvc.perform(post("/api/v1/auth/register")
            .contentType(MediaType.APPLICATION_JSON)
            .content(jsonBody(body("email", EMAIL, "password", "a".repeat(73)))))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value("password"));

    assertThat(jdbc.queryForObject("SELECT count(*) FROM users", Integer.class)).isZero();
  }

  @Test
  void registrationRejectsMalformedEmailAndUnknownFields() throws Exception {
    mvc.perform(post("/api/v1/auth/register")
            .contentType(MediaType.APPLICATION_JSON)
            .content(jsonBody(body("email", "not-an-email", "password", PASSWORD))))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("validation_error"))
        .andExpect(jsonPath("$.errors[0].field").value("email"));

    mvc.perform(post("/api/v1/auth/register")
            .contentType(MediaType.APPLICATION_JSON)
            .content(jsonBody(body("email", EMAIL, "password", PASSWORD, "nickname", "ada"))))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("invalid_json"));
  }

  @Test
  void signInReturnsAccessTokenAndHttpOnlyRefreshCookie() throws Exception {
    register(EMAIL, PASSWORD);

    MvcResult result = mvc.perform(post("/api/v1/auth/login")
            .contentType(MediaType.APPLICATION_JSON)
            .content(jsonBody(body("email", EMAIL, "password", PASSWORD))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.accessToken").isNotEmpty())
        .andExpect(jsonPath("$.tokenType").value("Bearer"))
        .andExpect(jsonPath("$.expiresIn").value(900))
        .andExpect(jsonPath("$.user.email").value(EMAIL))
        .andExpect(header().string(HttpHeaders.SET_COOKIE, allOf(
            containsString("cv_refresh="),
            containsString("HttpOnly"),
            containsString("Path=/api/v1/auth"),
            containsString("SameSite=Lax"),
            containsString("Max-Age=1209600"))))
        .andReturn();

    Cookie cookie = result.getResponse().getCookie(REFRESH_COOKIE);
    assertThat(cookie).isNotNull();
    assertThat(cookie.isHttpOnly()).isTrue();
    assertThat(cookie.getValue()).isNotBlank();
  }

  @Test
  void signInFailsIdenticallyForWrongPasswordAndUnknownEmail() throws Exception {
    register(EMAIL, PASSWORD);

    mvc.perform(post("/api/v1/auth/login")
            .contentType(MediaType.APPLICATION_JSON)
            .content(jsonBody(body("email", EMAIL, "password", "this is not the password"))))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("auth.invalid_credentials"))
        .andExpect(jsonPath("$.detail").value("Invalid email or password."))
        .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));

    mvc.perform(post("/api/v1/auth/login")
            .contentType(MediaType.APPLICATION_JSON)
            .content(jsonBody(body("email", "nobody@example.com", "password", PASSWORD))))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("auth.invalid_credentials"))
        .andExpect(jsonPath("$.detail").value("Invalid email or password."))
        .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
  }

  @Test
  void suspendedAccountCannotSignIn() throws Exception {
    register(EMAIL, PASSWORD);
    jdbc.update("UPDATE users SET status = 'SUSPENDED' WHERE email = ?", EMAIL);

    mvc.perform(post("/api/v1/auth/login")
            .contentType(MediaType.APPLICATION_JSON)
            .content(jsonBody(body("email", EMAIL, "password", PASSWORD))))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("auth.account_unavailable"));
  }

  @Test
  void meReturnsProfileWithValidTokenAndRejectsMissingOrInvalidToken() throws Exception {
    TestUser user = registerAndLogin(EMAIL);

    mvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(user.id().toString()))
        .andExpect(jsonPath("$.email").value(EMAIL))
        .andExpect(jsonPath("$.quota.availableBytes").value(1048576));

    mvc.perform(get("/api/v1/me"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("unauthorized"));

    mvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-token"))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void refreshRotatesTokenAndReuseRevokesTheWholeFamily() throws Exception {
    TestUser user = registerAndLogin(EMAIL);

    MvcResult refreshed = mvc.perform(post("/api/v1/auth/refresh").cookie(user.refreshCookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.accessToken").isNotEmpty())
        .andReturn();

    Cookie rotated = refreshed.getResponse().getCookie(REFRESH_COOKIE);
    assertThat(rotated).isNotNull();
    assertThat(rotated.getValue()).isNotEqualTo(user.refreshCookie().getValue());

    String rotatedAccessToken = JsonPath.read(refreshed.getResponse().getContentAsString(), "$.accessToken");
    mvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + rotatedAccessToken))
        .andExpect(status().isOk());

    // Presenting the already-rotated token is treated as theft.
    mvc.perform(post("/api/v1/auth/refresh").cookie(user.refreshCookie()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("auth.refresh_reused"))
        .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));

    // ... and the replacement token was revoked together with the family.
    mvc.perform(post("/api/v1/auth/refresh").cookie(rotated))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("auth.refresh_reused"));

    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM auth_sessions WHERE revoked_at IS NULL", Integer.class)).isZero();
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM audit_events WHERE action = 'AUTH_REFRESH_REUSE_DETECTED'", Integer.class))
        .isEqualTo(2);
  }

  @Test
  void signOutRevokesTheSessionAndClearsTheCookie() throws Exception {
    TestUser user = registerAndLogin(EMAIL);

    mvc.perform(post("/api/v1/auth/logout").cookie(user.refreshCookie()))
        .andExpect(status().isNoContent())
        .andExpect(header().string(HttpHeaders.SET_COOKIE, allOf(
            containsString("cv_refresh="), containsString("Max-Age=0"))));

    mvc.perform(post("/api/v1/auth/refresh").cookie(user.refreshCookie()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("auth.refresh_reused"));
  }

  @Test
  void signOutWithoutCookieIsIdempotent() throws Exception {
    mvc.perform(post("/api/v1/auth/logout"))
        .andExpect(status().isNoContent());
  }

  @Test
  void refreshWithoutCookieIsRejected() throws Exception {
    mvc.perform(post("/api/v1/auth/refresh"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("auth.refresh_missing"));
  }

  @Test
  void expiredRefreshTokenIsRejected() throws Exception {
    TestUser user = registerAndLogin(EMAIL);
    // created_at moves too: the table requires expires_at > created_at.
    jdbc.update("UPDATE auth_sessions SET created_at = now() - interval '15 days', "
        + "expires_at = now() - interval '1 day'");

    mvc.perform(post("/api/v1/auth/refresh").cookie(user.refreshCookie()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("auth.refresh_expired"));
  }

  @Test
  void passwordsAndRefreshTokensAreNeverStoredInClearText() throws Exception {
    TestUser user = registerAndLogin(EMAIL);

    String passwordHash = jdbc.queryForObject(
        "SELECT password_hash FROM users WHERE email = ?", String.class, EMAIL);
    assertThat(passwordHash).isNotEqualTo(PASSWORD).startsWith("$2");

    String tokenHash = jdbc.queryForObject("SELECT token_hash FROM auth_sessions", String.class);
    assertThat(tokenHash)
        .isNotEqualTo(user.refreshCookie().getValue())
        .matches("[0-9a-f]{64}");
  }

  @Test
  void authenticationEventsAreAudited() throws Exception {
    TestUser user = registerAndLogin(EMAIL);
    mvc.perform(post("/api/v1/auth/logout").cookie(user.refreshCookie()))
        .andExpect(status().isNoContent());

    List<String> actions = jdbc.queryForList("SELECT action FROM audit_events", String.class);
    assertThat(actions).containsExactlyInAnyOrder("AUTH_REGISTER", "AUTH_LOGIN", "AUTH_LOGOUT");
  }
}
