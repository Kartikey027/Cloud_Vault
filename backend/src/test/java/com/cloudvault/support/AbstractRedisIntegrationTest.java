package com.cloudvault.support;

import java.util.Set;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Base class for tests that need Redis in addition to the database. Every test starts with an empty
 * Redis database, so counters and cached pages never leak from one test into the next.
 */
public abstract class AbstractRedisIntegrationTest extends AbstractIntegrationTest {

  @Autowired
  protected StringRedisTemplate redis;

  @DynamicPropertySource
  static void registerTestRedis(DynamicPropertyRegistry registry) {
    TestRedis.register(registry);
  }

  @BeforeEach
  void resetRedis() {
    Assumptions.assumeTrue(
        TestRedis.isAvailable(), "Docker is unavailable; Redis tests are skipped");
    TestRedis.flush(redis);
  }

  protected Set<String> keys(String pattern) {
    return redis.keys(pattern);
  }

  /** Remaining lifetime of a key in seconds; {@code -2} when it does not exist. */
  protected long ttl(String key) {
    Long seconds = redis.getExpire(key);
    return seconds == null ? -2L : seconds;
  }
}
