package com.cloudvault.support;

import java.util.Set;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Base class for tests that need the database, object storage and Redis at the same time. */
public abstract class AbstractStorageRedisIntegrationTest extends AbstractStorageIntegrationTest {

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

  protected long ttl(String key) {
    Long seconds = redis.getExpire(key);
    return seconds == null ? -2L : seconds;
  }
}
