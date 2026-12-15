package com.cloudvault.ratelimit;

import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.metrics.CloudVaultMetrics;
import java.time.Clock;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Wires rate limiting into the MVC pipeline for {@code /api/v1/**}. The limiter is chosen here
 * rather than exposed as a bean, so no other component can depend on a Redis-backed limiter and
 * then fail when Redis is unavailable.
 */
@Configuration
public class RateLimitConfig implements WebMvcConfigurer {

  private final RateLimitInterceptor interceptor;

  public RateLimitConfig(
      CloudVaultProperties properties,
      StringRedisTemplate redis,
      Clock clock,
      CloudVaultMetrics metrics) {
    RateLimiter limiter = properties.rateLimit().enabled()
        ? new RedisRateLimiter(redis, clock)
        : (scope, identifier, policy) -> RateLimiter.Decision.allow(policy.limit());
    this.interceptor = new RateLimitInterceptor(limiter, properties, metrics);
  }

  @Override
  public void addInterceptors(InterceptorRegistry registry) {
    registry.addInterceptor(interceptor).addPathPatterns("/api/v1/**");
  }
}
