package com.cloudvault.upload.domain;

/**
 * Upload session lifecycle.
 *
 * <pre>
 * ACTIVE ──complete──▶ FINALIZING ──metadata commit──▶ COMPLETED
 *   │  └──abort / expiry / rejected data──▶ ABORTED | EXPIRED | FAILED
 * </pre>
 *
 * FINALIZING is durable on purpose: the object has already been assembled in the store, so a crash
 * before the metadata commit can be retried (or reconciled in Phase 9) instead of losing the upload.
 */
public enum UploadState {
  ACTIVE,
  FINALIZING,
  COMPLETED,
  ABORTED,
  EXPIRED,
  FAILED
}
