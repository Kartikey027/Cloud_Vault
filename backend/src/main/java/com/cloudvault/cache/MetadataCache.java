package com.cloudvault.cache;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/**
 * Cache-aside store for read-heavy metadata (listing and search pages). PostgreSQL is always the
 * authority: a miss, a deserialisation failure or an unavailable cache simply falls through to the
 * database, and every cached value has a short TTL.
 *
 * <p>Entries are grouped by owner through a generation counter. {@link #evictOwnerAfterCommit}
 * makes all of an owner's cached pages unreachable in one atomic step, once the transaction that
 * changed the data has committed.
 */
public interface MetadataCache {

  /** The owner's current generation. Entries written under an earlier generation are not returned. */
  long generation(UUID ownerId);

  <T> Optional<T> get(String key, Class<T> type);

  <T> void put(String key, T value, Duration ttl);

  /**
   * Invalidates everything cached for {@code ownerId}. When a transaction is active the
   * invalidation is deferred until it commits, so a reader can never cache pre-commit data under
   * the new generation.
   */
  void evictOwnerAfterCommit(UUID ownerId);
}
