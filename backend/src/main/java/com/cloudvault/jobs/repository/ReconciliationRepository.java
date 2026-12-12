package com.cloudvault.jobs.repository;

import java.util.HashSet;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * What still refers to an object in the store: every version, and every upload session that has
 * not ended. Reconciliation compares the store against this set; a key that is not in it and is
 * older than the grace period is garbage.
 */
@Repository
public class ReconciliationRepository {

  private final JdbcTemplate jdbc;

  public ReconciliationRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** Object keys of all versions and of the sessions that are still active or finalizing. */
  public Set<String> referencedObjectKeys() {
    Set<String> keys = new HashSet<>(jdbc.queryForList(
        "SELECT object_key FROM file_versions", String.class));
    keys.addAll(jdbc.queryForList(
        "SELECT object_key FROM upload_sessions WHERE state IN ('ACTIVE', 'FINALIZING')",
        String.class));
    return keys;
  }

  /** Storage-side upload ids of the sessions that are still active or finalizing. */
  public Set<String> liveMultipartUploadIds() {
    return new HashSet<>(jdbc.queryForList(
        """
        SELECT storage_upload_id
          FROM upload_sessions
         WHERE state IN ('ACTIVE', 'FINALIZING') AND storage_upload_id IS NOT NULL
        """,
        String.class));
  }
}
