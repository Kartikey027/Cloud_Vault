package com.cloudvault.upload.service;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Ephemeral hints about an upload that is being worked on, so other instances and future workers
 * can see activity without asking PostgreSQL or the object store.
 *
 * <pre>
 * cv:upload:{sessionId}:coord      hash   storageUploadId, lastPart, lastActivityAt
 * cv:upload:{sessionId}:progress   string bytes streamed through the API so far
 * </pre>
 *
 * Both keys carry a short TTL that is renewed on every activity. Nothing depends on them: the
 * session row and the store's part list stay authoritative, and a lost key is simply rebuilt by
 * the next activity (or ignored).
 */
public interface UploadCoordination {

  /** Records that the server just did something with the session. Never throws. */
  void recordActivity(UUID sessionId, String storageUploadId, int partNumber, long streamedBytes);

  /** @return the last recorded activity, or empty when there is none or it cannot be read */
  Optional<Activity> activity(UUID sessionId);

  /** Drops the hints, for example when the session has ended. */
  void forget(UUID sessionId);

  record Activity(
      String storageUploadId, int lastPart, Instant lastActivityAt, long streamedBytes) {}
}
