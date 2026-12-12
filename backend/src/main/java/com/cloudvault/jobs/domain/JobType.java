package com.cloudvault.jobs.domain;

/**
 * The kinds of background work. The value is stored as a string and is never renamed; the database
 * constraint in {@code V7} lists the same values.
 */
public enum JobType {
  /**
   * Expires abandoned upload sessions, finishes interrupted finalizations and aborts stray
   * multipart uploads.
   */
  UPLOAD_CLEANUP,
  /** Deletes the objects no version row and no live upload session refers to. */
  ORPHAN_RECONCILE,
  /** Computes the checksum and detects the content type of the versions that have neither. */
  CHECKSUM_EXTRACT,
  /** Recomputes the quota counters from the rows. */
  QUOTA_REPAIR,
  /** Purges what has left the recycle bin. */
  TRASH_PURGE,
  /** Recomputes the per-day audit counts. */
  AUDIT_AGGREGATE
}
