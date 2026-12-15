package com.cloudvault.identity.service;

import com.cloudvault.audit.AuditAction;
import com.cloudvault.audit.AuditResourceType;
import com.cloudvault.audit.AuditService;
import com.cloudvault.common.ApiException;
import com.cloudvault.common.Emails;
import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.identity.domain.AuthSession;
import com.cloudvault.identity.domain.QuotaAccount;
import com.cloudvault.identity.domain.User;
import com.cloudvault.identity.domain.UserStatus;
import com.cloudvault.identity.dto.AuthResponse;
import com.cloudvault.identity.dto.LoginRequest;
import com.cloudvault.identity.dto.MeResponse;
import com.cloudvault.identity.dto.RegisterRequest;
import com.cloudvault.identity.dto.UserSummary;
import com.cloudvault.identity.repository.AuthSessionRepository;
import com.cloudvault.identity.repository.QuotaAccountRepository;
import com.cloudvault.identity.repository.UserRepository;
import com.cloudvault.identity.security.TokenHasher;
import com.cloudvault.metrics.CloudVaultMetrics;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Registration, sign-in, refresh-token rotation and sign-out. See ADR-001. */
@Service
public class AuthService {

  private static final Logger log = LoggerFactory.getLogger(AuthService.class);
  private static final int MAX_DISPLAY_NAME_LENGTH = 120;

  private final UserRepository users;
  private final QuotaAccountRepository quotas;
  private final AuthSessionRepository sessions;
  private final PasswordEncoder passwordEncoder;
  private final JwtService jwtService;
  private final AuditService audit;
  private final CloudVaultProperties properties;
  private final Clock clock;
  private final SignInThrottle throttle;
  private final CloudVaultMetrics metrics;
  private final String dummyPasswordHash;

  public AuthService(
      UserRepository users,
      QuotaAccountRepository quotas,
      AuthSessionRepository sessions,
      PasswordEncoder passwordEncoder,
      JwtService jwtService,
      AuditService audit,
      CloudVaultProperties properties,
      Clock clock,
      SignInThrottle throttle,
      CloudVaultMetrics metrics) {
    this.users = users;
    this.quotas = quotas;
    this.sessions = sessions;
    this.passwordEncoder = passwordEncoder;
    this.jwtService = jwtService;
    this.audit = audit;
    this.properties = properties;
    this.clock = clock;
    this.throttle = throttle;
    this.metrics = metrics;
    // Compared against when the email is unknown, so that sign-in timing does not
    // reveal whether an account exists.
    this.dummyPasswordHash = passwordEncoder.encode(UUID.randomUUID().toString());
  }

  @Transactional
  public MeResponse register(RegisterRequest request) {
    String email = Emails.normalize(request.email());
    PasswordPolicy.validate(request.password());
    String displayName = normalizeDisplayName(request.displayName());
    if (users.existsByEmail(email)) {
      throw emailTaken();
    }

    Instant now = clock.instant();
    User user = new User(
        UUID.randomUUID(),
        email,
        passwordEncoder.encode(request.password()),
        displayName,
        UserStatus.ACTIVE,
        now);
    try {
      users.saveAndFlush(user);
    } catch (DataIntegrityViolationException exception) {
      // Lost a race against a concurrent registration for the same address.
      throw emailTaken();
    }
    QuotaAccount quota = quotas.save(
        new QuotaAccount(user.getId(), properties.quota().defaultBytes(), now));
    audit.record(user.getId(), AuditAction.AUTH_REGISTER, AuditResourceType.USER, user.getId(),
        Map.of("email", email));
    return MeResponse.of(user, quota);
  }

  @Transactional
  public AuthResult login(LoginRequest request, ClientInfo client) {
    String email = Emails.normalize(request.email());
    long retryAfter = throttle.retryAfterSeconds(email, client.ipAddress());
    if (retryAfter > 0) {
      // The same answer for a known and for an unknown address, so it reveals nothing.
      metrics.signIn("throttled");
      throw ApiException.tooManyRequests(
          "auth.too_many_attempts",
          "Too many failed sign-in attempts. Try again in " + retryAfter + " seconds.",
          retryAfter);
    }
    Optional<User> found = users.findByEmail(email);
    String hash = found.map(User::getPasswordHash).orElse(dummyPasswordHash);
    boolean passwordMatches =
        PasswordPolicy.isWithinBcryptLimit(request.password())
            && passwordEncoder.matches(request.password(), hash);
    if (found.isEmpty() || !passwordMatches) {
      throttle.recordFailure(email, client.ipAddress());
      metrics.signIn("invalid_credentials");
      throw ApiException.unauthorized("auth.invalid_credentials", "Invalid email or password.");
    }

    User user = found.get();
    if (!user.isActive()) {
      metrics.signIn("account_unavailable");
      throw ApiException.forbidden("auth.account_unavailable", "This account is not available for sign-in.");
    }

    Instant now = clock.instant();
    sessions.deleteExpiredForUser(user.getId(), now);
    NewSession created = newSession(user.getId(), UUID.randomUUID(), now, client);
    sessions.save(created.session());
    throttle.recordSuccess(email, client.ipAddress());
    metrics.signIn("success");
    audit.record(user.getId(), AuditAction.AUTH_LOGIN, AuditResourceType.USER, user.getId(),
        Map.of("sessionId", created.session().getId().toString()));
    return buildResult(user, created.rawToken());
  }

  /**
   * Rotates the refresh token. Authentication failures deliberately do not roll back: when a
   * revoked token is presented the whole session family is revoked and that revocation must be
   * durable.
   */
  @Transactional(noRollbackFor = ApiException.class)
  public AuthResult refresh(String rawToken, ClientInfo client) {
    if (rawToken == null || rawToken.isBlank()) {
      throw ApiException.unauthorized("auth.refresh_missing", "The refresh token is missing.");
    }
    Instant now = clock.instant();
    AuthSession session = sessions.findByTokenHash(TokenHasher.sha256Hex(rawToken))
        .orElseThrow(() -> ApiException.unauthorized("auth.refresh_invalid", "The refresh token is invalid."));

    if (session.isRevoked()) {
      UUID userId = session.getUserId();
      UUID familyId = session.getFamilyId();
      int revoked = sessions.revokeFamily(familyId, now);
      audit.record(userId, AuditAction.AUTH_REFRESH_REUSE_DETECTED, AuditResourceType.USER, userId,
          Map.of("familyId", familyId.toString(), "revokedSessions", revoked));
      log.warn("Refresh token reuse detected for user {} (family {}); revoked {} session(s)",
          userId, familyId, revoked);
      throw ApiException.unauthorized(
          "auth.refresh_reused", "The refresh token has already been used. Please sign in again.");
    }
    if (session.isExpiredAt(now)) {
      throw ApiException.unauthorized(
          "auth.refresh_expired", "The refresh token has expired. Please sign in again.");
    }

    User user = users.findById(session.getUserId())
        .orElseThrow(() -> ApiException.unauthorized("auth.refresh_invalid", "The refresh token is invalid."));
    if (!user.isActive()) {
      throw ApiException.forbidden("auth.account_unavailable", "This account is not available for sign-in.");
    }

    NewSession rotated = newSession(user.getId(), session.getFamilyId(), now, client);
    sessions.save(rotated.session());
    session.revoke(now, rotated.session().getId());
    audit.record(user.getId(), AuditAction.AUTH_REFRESH, AuditResourceType.USER, user.getId(),
        Map.of("sessionId", rotated.session().getId().toString()));
    return buildResult(user, rotated.rawToken());
  }

  /** Revokes every rotation of the presented session, so a stolen token cannot outlive sign-out. */
  @Transactional
  public void logout(String rawToken) {
    if (rawToken == null || rawToken.isBlank()) {
      return;
    }
    sessions.findByTokenHash(TokenHasher.sha256Hex(rawToken)).ifPresent(session -> {
      UUID userId = session.getUserId();
      UUID familyId = session.getFamilyId();
      sessions.revokeFamily(familyId, clock.instant());
      audit.record(userId, AuditAction.AUTH_LOGOUT, AuditResourceType.USER, userId,
          Map.of("familyId", familyId.toString()));
    });
  }

  private NewSession newSession(UUID userId, UUID familyId, Instant now, ClientInfo client) {
    String rawToken = TokenHasher.randomToken();
    AuthSession session = new AuthSession(
        UUID.randomUUID(),
        userId,
        TokenHasher.sha256Hex(rawToken),
        familyId,
        now,
        now.plus(properties.security().refreshCookie().ttl()),
        client.userAgent(),
        client.ipAddress());
    return new NewSession(session, rawToken);
  }

  private AuthResult buildResult(User user, String rawRefreshToken) {
    JwtService.IssuedAccessToken accessToken = jwtService.issue(user);
    AuthResponse response = new AuthResponse(
        accessToken.token(),
        "Bearer",
        accessToken.ttl().toSeconds(),
        new UserSummary(user.getId(), user.getEmail(), user.getDisplayName()));
    return new AuthResult(response, rawRefreshToken);
  }

  private static String normalizeDisplayName(String raw) {
    if (raw == null) {
      return null;
    }
    String trimmed = raw.trim();
    if (trimmed.isEmpty()) {
      return null;
    }
    return trimmed.length() <= MAX_DISPLAY_NAME_LENGTH
        ? trimmed
        : trimmed.substring(0, MAX_DISPLAY_NAME_LENGTH);
  }

  private static ApiException emailTaken() {
    return ApiException.conflict("auth.email_taken", "An account with this email already exists.");
  }

  private record NewSession(AuthSession session, String rawToken) {}
}
