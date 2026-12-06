package com.cloudvault.cache;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * Redis-backed metadata cache. Every method degrades to a miss when Redis is unavailable: the
 * request is then served from PostgreSQL, which is the authority anyway.
 */
public class RedisMetadataCache implements MetadataCache {

  private static final Logger log = LoggerFactory.getLogger(RedisMetadataCache.class);

  private final StringRedisTemplate redis;
  private final JsonMapper json;

  public RedisMetadataCache(StringRedisTemplate redis, JsonMapper json) {
    this.redis = redis;
    this.json = json;
  }

  @Override
  public long generation(UUID ownerId) {
    try {
      String value = redis.opsForValue().get(CacheKeys.generation(ownerId));
      // An owner that has never been invalidated has no key and generation 0. The first INCR
      // yields 1, so even that first invalidation moves pages cached under 0 out of reach.
      return value == null ? 0L : Long.parseLong(value);
    } catch (RuntimeException exception) {
      log.debug("Cache generation unavailable for {}: {}", ownerId, exception.getMessage());
      return 0L;
    }
  }

  @Override
  public <T> Optional<T> get(String key, Class<T> type) {
    try {
      String value = redis.opsForValue().get(key);
      if (value == null) {
        return Optional.empty();
      }
      return Optional.of(json.readValue(value, type));
    } catch (RuntimeException exception) {
      // Includes a value written by a different version of the DTO: treat it as a miss.
      log.debug("Cache read failed for {}: {}", key, exception.getMessage());
      return Optional.empty();
    }
  }

  @Override
  public <T> void put(String key, T value, Duration ttl) {
    try {
      redis.opsForValue().set(key, json.writeValueAsString(value), ttl);
    } catch (RuntimeException exception) {
      log.debug("Cache write failed for {}: {}", key, exception.getMessage());
    }
  }

  @Override
  public void evictOwnerAfterCommit(UUID ownerId) {
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
        @Override
        public void afterCommit() {
          bump(ownerId);
        }
      });
    } else {
      bump(ownerId);
    }
  }

  private void bump(UUID ownerId) {
    try {
      redis.opsForValue().increment(CacheKeys.generation(ownerId));
    } catch (RuntimeException exception) {
      // Pages cached under the old generation stay reachable until their TTL. That is the bound
      // on staleness when Redis fails exactly at a mutation.
      log.warn("Could not invalidate cached listings for {}: {}", ownerId, exception.getMessage());
    }
  }
}
