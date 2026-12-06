package com.cloudvault.upload.service;

import java.util.Optional;
import java.util.UUID;

/** Used when upload coordination is switched off. */
public class NoOpUploadCoordination implements UploadCoordination {

  @Override
  public void recordActivity(
      UUID sessionId, String storageUploadId, int partNumber, long streamedBytes) {
    // Nothing to do.
  }

  @Override
  public Optional<Activity> activity(UUID sessionId) {
    return Optional.empty();
  }

  @Override
  public void forget(UUID sessionId) {
    // Nothing to do.
  }
}
