package com.cloudvault.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import com.cloudvault.jobs.domain.JobType;
import com.cloudvault.jobs.service.JobService;
import com.cloudvault.jobs.service.JobWorker;
import com.cloudvault.storage.ObjectKeys;
import com.cloudvault.support.AbstractIntegrationTest;
import com.jayway.jsonpath.JsonPath;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Quota repair (ADR-011): the counters are recomputed from the rows — every version of every file
 * the user still has, the recycle bin included, and the reservations of the sessions that have not
 * ended. A counter that drifted is corrected and the correction is audited.
 */
class QuotaRepairIT extends AbstractIntegrationTest {

  @Autowired
  private JobService jobs;

  @Autowired
  private JobWorker worker;

  // ---- Tests ---------------------------------------------------------------------------------

  @Test
  void driftedCountersAreRecomputedFromTheRowsAndTheCorrectionIsAudited() {
    UUID user = insertUser("drift@example.com");
    UUID fileId = insertFile(user, null, "report.txt");
    insertVersion(fileId, 1000);
    UUID binFile = insertFile(user, null, "deleted.txt");
    insertVersion(binFile, 500);
    jdbc.update("UPDATE files SET deleted_at = now() WHERE id = ?", binFile);
    insertSession(user, "ACTIVE", 300, null);
    insertSession(user, "FINALIZING", 200, null);
    insertSession(user, "EXPIRED", 999, null);
    insertSession(user, "COMPLETED", 999, fileId);
    // Drift, as if a bug had lost both counters.
    jdbc.update(
        "UPDATE quota_accounts SET used_bytes = 7, reserved_bytes = 9 WHERE user_id = ?", user);

    runJob(JobType.QUOTA_REPAIR);

    assertThat(usedBytes(user)).isEqualTo(1500);
    assertThat(reservedBytes(user)).isEqualTo(500);
    String audit = jdbc.queryForObject(
        "SELECT metadata::text FROM audit_events WHERE actor_id = ? AND action = 'QUOTA_REPAIRED'",
        String.class, user);
    assertThat(JsonPath.<Integer>read(audit, "$.usedBefore")).isEqualTo(7);
    assertThat(JsonPath.<Integer>read(audit, "$.usedAfter")).isEqualTo(1500);
    assertThat(JsonPath.<Integer>read(audit, "$.reservedBefore")).isEqualTo(9);
    assertThat(JsonPath.<Integer>read(audit, "$.reservedAfter")).isEqualTo(500);
    assertThat(jdbc.queryForObject(
        "SELECT version FROM quota_accounts WHERE user_id = ?", Long.class, user)).isEqualTo(1L);
  }

  @Test
  void correctAccountsAreLeftAlone() {
    UUID user = insertUser("correct@example.com");
    UUID fileId = insertFile(user, null, "report.txt");
    insertVersion(fileId, 1000);
    insertSession(user, "ACTIVE", 300, null);
    // The counters already agree with the rows.
    jdbc.update(
        "UPDATE quota_accounts SET used_bytes = 1000, reserved_bytes = 300 WHERE user_id = ?",
        user);

    runJob(JobType.QUOTA_REPAIR);

    assertThat(usedBytes(user)).isEqualTo(1000);
    assertThat(reservedBytes(user)).isEqualTo(300);
    assertThat(repairs(user)).isZero();
    assertThat(jdbc.queryForObject(
        "SELECT version FROM quota_accounts WHERE user_id = ?", Long.class, user)).isZero();
  }

  @Test
  void onlyTheDriftedAccountIsTouched() {
    UUID drifted = insertUser("drifted@example.com");
    UUID healthy = insertUser("healthy@example.com");
    UUID healthyFile = insertFile(healthy, null, "healthy.txt");
    insertVersion(healthyFile, 400);
    jdbc.update("UPDATE quota_accounts SET used_bytes = 400 WHERE user_id = ?", healthy);
    jdbc.update("UPDATE quota_accounts SET used_bytes = 1 WHERE user_id = ?", drifted);

    runJob(JobType.QUOTA_REPAIR);

    assertThat(usedBytes(drifted)).isZero();
    assertThat(repairs(drifted)).isEqualTo(1);
    assertThat(usedBytes(healthy)).isEqualTo(400);
    assertThat(repairs(healthy)).isZero();
    assertThat(jdbc.queryForObject(
        "SELECT version FROM quota_accounts WHERE user_id = ?", Long.class, healthy)).isZero();
  }

  @Test
  void runningTheJobAgainFindsNothingLeftToRepair() {
    UUID user = insertUser("again@example.com");
    UUID fileId = insertFile(user, null, "report.txt");
    insertVersion(fileId, 1000);
    jdbc.update("UPDATE quota_accounts SET reserved_bytes = 42 WHERE user_id = ?", user);

    runJob(JobType.QUOTA_REPAIR);
    runJob(JobType.QUOTA_REPAIR);

    assertThat(usedBytes(user)).isEqualTo(1000);
    assertThat(reservedBytes(user)).isZero();
    assertThat(repairs(user)).isEqualTo(1);
  }

  // ---- Helpers -------------------------------------------------------------------------------

  private void runJob(JobType type) {
    jobs.enqueueNow(type).orElseThrow();
    worker.runOnce();
    Map<String, Object> row = jdbc.queryForMap(
        "SELECT state, coalesce(last_error, '') AS last_error FROM background_jobs WHERE type = ? "
            + "ORDER BY created_at DESC, updated_at DESC LIMIT 1",
        type.name());
    assertThat(row.get("state")).as("job outcome: %s", row.get("last_error")).isEqualTo("DONE");
  }

  private long usedBytes(UUID user) {
    return jdbc.queryForObject(
        "SELECT used_bytes FROM quota_accounts WHERE user_id = ?", Long.class, user);
  }

  private long reservedBytes(UUID user) {
    return jdbc.queryForObject(
        "SELECT reserved_bytes FROM quota_accounts WHERE user_id = ?", Long.class, user);
  }

  private int repairs(UUID user) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM audit_events WHERE actor_id = ? AND action = 'QUOTA_REPAIRED'",
        Integer.class, user);
  }

  private UUID insertUser(String email) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO users (id, email, password_hash, status) VALUES (?, ?, ?, 'ACTIVE')",
        id, email, "$2a$12$not-a-real-hash-used-only-for-schema-tests");
    jdbc.update("INSERT INTO quota_accounts (user_id, quota_bytes) VALUES (?, ?)", id, 1048576L);
    return id;
  }

  private void insertVersion(UUID fileId, long size) {
    jdbc.update(
        "INSERT INTO file_versions (id, file_id, version_number, object_key, size_bytes) "
            + "VALUES (?, ?, 1, ?, ?)",
        UUID.randomUUID(), fileId, ObjectKeys.random(), size);
  }

  private void insertSession(UUID owner, String state, long reservation, UUID fileId) {
    jdbc.update(
        "INSERT INTO upload_sessions (id, user_id, intended_name, normalized_name, total_size, "
            + "chunk_size, part_count, content_type, state, object_key, reservation_bytes, "
            + "file_id, expires_at) "
            + "VALUES (?, ?, 'notes.txt', 'notes.txt', 10, 5, 2, 'text/plain', ?, ?, ?, ?, "
            + "now() + interval '1 hour')",
        UUID.randomUUID(), owner, state, ObjectKeys.random(), reservation, fileId);
  }
}
