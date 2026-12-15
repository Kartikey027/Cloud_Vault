package com.cloudvault.ratelimit;

import com.cloudvault.common.ApiException;
import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.identity.security.AuthenticatedUser;
import com.cloudvault.metrics.CloudVaultMetrics;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Applies the rate-limit policies to the API. It runs after the security filter chain, so an
 * authenticated caller is counted by user id and an anonymous one by remote address.
 *
 * <p>Denied requests get {@code 429} with a {@code Retry-After} header and the standard problem
 * document (code {@code rate_limited}). Allowed requests carry {@code X-RateLimit-Limit} and
 * {@code X-RateLimit-Remaining}.
 */
public class RateLimitInterceptor implements HandlerInterceptor {

  static final String SCOPE_AUTH = "auth";
  static final String SCOPE_UPLOAD = "upload";
  static final String SCOPE_UPLOAD_PART = "upload-part";
  static final String SCOPE_API = "api";
  static final String SCOPE_SHARE_LINK = "share-link";

  private final RateLimiter limiter;
  private final CloudVaultProperties properties;
  private final CloudVaultMetrics metrics;

  public RateLimitInterceptor(
      RateLimiter limiter, CloudVaultProperties properties, CloudVaultMetrics metrics) {
    this.limiter = limiter;
    this.properties = properties;
    this.metrics = metrics;
  }

  @Override
  public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
    CloudVaultProperties.RateLimit limits = properties.rateLimit();
    if (!limits.enabled()) {
      return true;
    }
    String scope = scopeFor(request);
    if (scope == null) {
      return true;
    }
    CloudVaultProperties.RateLimit.Policy policy = policyFor(scope, limits);
    RateLimiter.Decision decision = limiter.acquire(scope, identifier(request), policy);
    response.setHeader("X-RateLimit-Limit", String.valueOf(policy.limit()));
    response.setHeader("X-RateLimit-Remaining", String.valueOf(decision.remaining()));
    if (decision.allowed()) {
      return true;
    }
    response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(decision.retryAfterSeconds()));
    metrics.rateLimited(scope);
    throw new ApiException(
        HttpStatus.TOO_MANY_REQUESTS,
        "rate_limited",
        "Too many requests. Try again in " + decision.retryAfterSeconds() + " seconds.");
  }

  /** @return the policy scope for this request, or {@code null} when it is not rate limited */
  static String scopeFor(HttpServletRequest request) {
    String path = request.getRequestURI();
    if (path == null || !path.startsWith("/api/v1/")) {
      return null;
    }
    if (path.startsWith("/api/v1/auth/")) {
      return SCOPE_AUTH;
    }
    // A link token is the only credential here, so an anonymous call is counted against the
    // link budget (Phase 7). A signed-in caller opening a link is an ordinary API call.
    if (path.startsWith("/api/v1/shares/")
        && !path.equals("/api/v1/shares/received")
        && isAnonymous()) {
      return SCOPE_SHARE_LINK;
    }
    if (path.startsWith("/api/v1/uploads/")) {
      boolean partUpload = "PUT".equals(request.getMethod())
          && path.matches("/api/v1/uploads/[^/]+/parts/[^/]+");
      return partUpload ? SCOPE_UPLOAD_PART : SCOPE_UPLOAD;
    }
    if (path.equals("/api/v1/uploads")) {
      return SCOPE_UPLOAD;
    }
    return SCOPE_API;
  }

  private static CloudVaultProperties.RateLimit.Policy policyFor(
      String scope, CloudVaultProperties.RateLimit limits) {
    return switch (scope) {
      case SCOPE_AUTH -> limits.auth();
      case SCOPE_UPLOAD -> limits.upload();
      case SCOPE_UPLOAD_PART -> limits.uploadPart();
      case SCOPE_SHARE_LINK -> limits.shareLink();
      default -> limits.api();
    };
  }

  private static boolean isAnonymous() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    return authentication == null || authentication instanceof AnonymousAuthenticationToken;
  }

  private static String identifier(HttpServletRequest request) {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication != null && authentication.getPrincipal() instanceof AuthenticatedUser user) {
      return "u:" + user.id();
    }
    // Behind a reverse proxy this is the proxy's address; trust forwarded headers only once the
    // deployment is configured to (Phase 14).
    return "ip:" + request.getRemoteAddr();
  }
}
