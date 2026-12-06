package com.cloudvault.ratelimit;

import com.cloudvault.config.CloudVaultProperties;

/**
 * Counts requests per caller and scope. Implementations never throw: when the counter cannot be
 * consulted the request is allowed (fail open), because the limiter protects against abuse and is
 * not an authorisation boundary.
 */
public interface RateLimiter {

  Decision acquire(String scope, String identifier, CloudVaultProperties.RateLimit.Policy policy);

  /** @param retryAfterSeconds how long until the current window ends; only meaningful when denied */
  record Decision(boolean allowed, int remaining, long retryAfterSeconds) {

    public static Decision allow(int remaining) {
      return new Decision(true, remaining, 0);
    }
  }
}
