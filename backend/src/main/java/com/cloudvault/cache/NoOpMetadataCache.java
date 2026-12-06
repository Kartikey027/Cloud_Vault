package com.cloudvault.cache;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/** Used when the cache is switched off: every read is a miss and nothing is stored. */
public class NoOpMetadataCache implements MetadataCache {

  @Override
  public long generation(UUID ownerId) {
    return 0L;
  }

  @Override
  public <T> Optional<T> get(String key, Class<T> type) {
    return Optional.empty();
  }

  @Override
  public <T> void put(String key, T value, Duration ttl) {
    // Nothing to do.
  }

  @Override
  public void evictOwnerAfterCommit(UUID ownerId) {
    // Nothing to do.
  }
}
