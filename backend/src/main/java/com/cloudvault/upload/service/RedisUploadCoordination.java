package com.cloudvault.upload.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StringRedisTemplate;

/** Redis-backed {@link UploadCoordination}. Every operation is best effort. */
public class RedisUploadCoordination implements UploadCoordination {

  private static final Logger log = LoggerFactory.getLogger(RedisUploadCoordination.class);
  private static final String COORD_FIELD_UPLOAD_ID = "storageUploadId";
  private static final String COORD_FIELD_LAST_PART = "lastPart";
  private static final String COORD_FIELD_LAST_ACTIVITY = "lastActivityAt";

  private final StringRedisTemplate redis;
  private final Duration ttl;
  private final Clock clock;

  public RedisUploadCoordination(StringRedisTemplate redis, Duration ttl, Clock clock) {
    this.redis = redis;
    this.ttl = ttl;
    this.clock = clock;
  }

  static String coordKey(UUID sessionId) {
    return "cv:upload:" + sessionId + ":coord";
  }

  static String progressKey(UUID sessionId) {
    return "cv:upload:" + sessionId + ":progress";
  }

  @Override
  public void recordActivity(
      UUID sessionId, String storageUploadId, int partNumber, long streamedBytes) {
    String coordKey = coordKey(sessionId);
    String progressKey = progressKey(sessionId);
    Map<String, String> fields = Map.of(
        COORD_FIELD_UPLOAD_ID, storageUploadId == null ? "" : storageUploadId,
        COORD_FIELD_LAST_PART, String.valueOf(partNumber),
        COORD_FIELD_LAST_ACTIVITY, clock.instant().toString());
    try {
      redis.executePipelined(new SessionCallback<Object>() {
        @Override
        @SuppressWarnings("unchecked")
        public Object execute(RedisOperations operations) {
          operations.opsForHash().putAll(coordKey, fields);
          operations.expire(coordKey, ttl);
          operations.opsForValue().set(progressKey, String.valueOf(streamedBytes), ttl);
          return null;
        }
      });
    } catch (RuntimeException exception) {
      log.debug("Could not record upload activity for {}: {}", sessionId, exception.getMessage());
    }
  }

  @Override
  public Optional<Activity> activity(UUID sessionId) {
    try {
      Map<Object, Object> fields = redis.opsForHash().entries(coordKey(sessionId));
      if (fields.isEmpty()) {
        return Optional.empty();
      }
      String progress = redis.opsForValue().get(progressKey(sessionId));
      return Optional.of(new Activity(
          text(fields.get(COORD_FIELD_UPLOAD_ID)),
          (int) number(fields.get(COORD_FIELD_LAST_PART)),
          Instant.parse(text(fields.get(COORD_FIELD_LAST_ACTIVITY))),
          number(progress)));
    } catch (RuntimeException exception) {
      log.debug("Could not read upload activity for {}: {}", sessionId, exception.getMessage());
      return Optional.empty();
    }
  }

  @Override
  public void forget(UUID sessionId) {
    try {
      redis.delete(java.util.List.of(coordKey(sessionId), progressKey(sessionId)));
    } catch (RuntimeException exception) {
      log.debug("Could not clear upload activity for {}: {}", sessionId, exception.getMessage());
    }
  }

  private static String text(Object value) {
    return value == null ? "" : value.toString();
  }

  private static long number(Object value) {
    if (value == null || value.toString().isBlank()) {
      return 0L;
    }
    try {
      return Long.parseLong(value.toString());
    } catch (NumberFormatException exception) {
      return 0L;
    }
  }
}
