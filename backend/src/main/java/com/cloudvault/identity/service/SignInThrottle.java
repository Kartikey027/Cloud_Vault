package com.cloudvault.identity.service;

import com.cloudvault.config.CloudVaultProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Counts failed sign-in attempts per e-mail address and source address, so password guessing is
 * slowed down even while Redis is unavailable and the rate limiter fails open (ADR-008).
 *
 * <p>The state is in memory and belongs to one instance: it starts empty after a restart, several
 * instances each hold their own count, and behind a reverse proxy every caller shares the proxy's
 * address until forwarded headers are trusted. It is a second line of defence behind the
 * {@code auth} rate-limit scope, not a replacement for it, and it never decides authorisation.
 *
 * <p>The table is bounded: at most {@code max-entries} callers are tracked, expired entries are
 * dropped when it is full, and a caller that is new while it is full is not tracked at all.
 */
@Component
public class SignInThrottle {

  private final ConcurrentHashMap<String, Attempt> attempts = new ConcurrentHashMap<>();
  private final CloudVaultProperties.SignInThrottle config;
  private final Clock clock;

  @Autowired
  public SignInThrottle(CloudVaultProperties properties, Clock clock) {
    this(properties.security().signInThrottle(), clock);
  }

  SignInThrottle(CloudVaultProperties.SignInThrottle config, Clock clock) {
    this.config = config;
    this.clock = clock;
  }

  /**
   * @return how long the caller has to wait before trying again, or {@code 0} when it may try now
   */
  public long retryAfterSeconds(String email, String ipAddress) {
    if (!config.enabled()) {
      return 0;
    }
    Attempt attempt = attempts.get(key(email, ipAddress));
    if (attempt == null || attempt.failures() < config.maxFailures()) {
      return 0;
    }
    Instant now = clock.instant();
    if (!attempt.windowEndsAt().isAfter(now)) {
      return 0;
    }
    return Math.max(1L, Duration.between(now, attempt.windowEndsAt()).toSeconds());
  }

  /** Counts one failed attempt. The first failure of a caller opens its window. */
  public void recordFailure(String email, String ipAddress) {
    if (!config.enabled()) {
      return;
    }
    String key = key(email, ipAddress);
    Instant now = clock.instant();
    if (attempts.size() >= config.maxEntries() && !attempts.containsKey(key)) {
      attempts.entrySet().removeIf(entry -> !entry.getValue().windowEndsAt().isAfter(now));
      if (attempts.size() >= config.maxEntries()) {
        return;
      }
    }
    attempts.compute(key, (ignored, current) -> {
      if (current == null || !current.windowEndsAt().isAfter(now)) {
        return new Attempt(1, now.plus(config.window()));
      }
      return new Attempt(current.failures() + 1, current.windowEndsAt());
    });
  }

  /** A successful sign-in forgets the caller's failures. */
  public void recordSuccess(String email, String ipAddress) {
    if (config.enabled()) {
      attempts.remove(key(email, ipAddress));
    }
  }

  /** How many callers are currently tracked; for tests and diagnostics. */
  int tracked() {
    return attempts.size();
  }

  private static String key(String email, String ipAddress) {
    return email + '\n' + ipAddress;
  }

  private record Attempt(int failures, Instant windowEndsAt) {}
}
