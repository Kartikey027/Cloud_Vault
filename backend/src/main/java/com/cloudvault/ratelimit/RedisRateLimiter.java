package com.cloudvault.ratelimit;

import com.cloudvault.config.CloudVaultProperties;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/**
 * Fixed-window rate limiting on Redis.
 *
 * <p>The counter and its expiry are set by one Lua script, so {@code INCR} and {@code PEXPIRE}
 * cannot interleave with another client: two concurrent first requests cannot both leave the key
 * without a TTL, and a counter never outlives its window.
 *
 * <p>Key: {@code cv:rl:{scope}:{identifier}:{windowStart}}. The window start is part of the key,
 * so a new window is a new key and the old one simply expires.
 *
 * <p>Failure policy: fail open. If Redis cannot be reached or the script fails, the request is
 * allowed and a warning is logged (the first failure and then every hundredth, to keep logs
 * readable during an outage).
 */
public class RedisRateLimiter implements RateLimiter {

  private static final Logger log = LoggerFactory.getLogger(RedisRateLimiter.class);
  private static final String KEY_PREFIX = "cv:rl:";
  private static final long LOG_EVERY = 100;

  @SuppressWarnings("rawtypes")
  private static final DefaultRedisScript<List> SCRIPT = new DefaultRedisScript<>("""
      local count = redis.call('INCR', KEYS[1])
      local ttl = redis.call('PTTL', KEYS[1])
      if ttl < 0 then
        redis.call('PEXPIRE', KEYS[1], ARGV[1])
        ttl = tonumber(ARGV[1])
      end
      return {count, ttl}
      """, List.class);

  private final StringRedisTemplate redis;
  private final Clock clock;
  private final AtomicLong failures = new AtomicLong();

  public RedisRateLimiter(StringRedisTemplate redis, Clock clock) {
    this.redis = redis;
    this.clock = clock;
  }

  @Override
  public Decision acquire(String scope, String identifier, CloudVaultProperties.RateLimit.Policy policy) {
    long windowMillis = Math.max(1L, policy.window().toMillis());
    long windowStart = clock.millis() / windowMillis;
    String key = KEY_PREFIX + scope + ':' + identifier + ':' + windowStart;
    try {
      List<?> result = redis.execute(SCRIPT, List.of(key), String.valueOf(windowMillis));
      if (result == null || result.size() < 2) {
        return allow(policy);
      }
      long count = toLong(result.get(0));
      long ttlMillis = Math.max(0L, toLong(result.get(1)));
      int remaining = (int) Math.max(0L, policy.limit() - count);
      boolean allowed = count <= policy.limit();
      return new Decision(allowed, remaining, (ttlMillis + 999) / 1000);
    } catch (RuntimeException exception) {
      long seen = failures.incrementAndGet();
      if (seen % LOG_EVERY == 1) {
        log.warn("Rate limiting is unavailable ({}); allowing requests", exception.getMessage());
      }
      return allow(policy);
    }
  }

  private static Decision allow(CloudVaultProperties.RateLimit.Policy policy) {
    return Decision.allow(policy.limit());
  }

  private static long toLong(Object value) {
    return value instanceof Number number ? number.longValue() : Long.parseLong(value.toString());
  }
}
