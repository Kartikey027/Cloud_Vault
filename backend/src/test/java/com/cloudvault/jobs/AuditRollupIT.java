package com.cloudvault.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.cloudvault.jobs.domain.JobType;
import com.cloudvault.jobs.service.JobService;
import com.cloudvault.jobs.service.JobWorker;
import com.cloudvault.support.AbstractIntegrationTest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Audit aggregation (ADR-011): one row per UTC day and action. The last two days are recomputed on
 * every run, so the counts follow new events and a late event is picked up — and because nothing
 * is incremented, a run that happens twice says the same thing.
 */
class AuditRollupIT extends AbstractIntegrationTest {

  @Autowired
  private JobService jobs;

  @Autowired
  private JobWorker worker;

  // ---- Tests ---------------------------------------------------------------------------------

  @Test
  void countsAreRecomputedForTodayAndYesterday() {
    UUID user = insertUser("audit@example.com");
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    for (int index = 0; index < 3; index++) {
      insertEvent(user, "AUTH_LOGIN", today.atTime(12, 0).toInstant(ZoneOffset.UTC));
    }
    for (int index = 0; index < 2; index++) {
      insertEvent(user, "AUTH_LOGIN", today.minusDays(1).atTime(23, 59).toInstant(ZoneOffset.UTC));
    }
    insertEvent(user, "FILE_UPLOADED", today.minusDays(1).atTime(8, 0).toInstant(ZoneOffset.UTC));
    for (int index = 0; index < 4; index++) {
      insertEvent(user, "AUTH_LOGIN", today.minusDays(3).atTime(12, 0).toInstant(ZoneOffset.UTC));
    }

    runJob(JobType.AUDIT_AGGREGATE);

    assertThat(rollups()).containsExactlyInAnyOrder(
        tuple(today, "AUTH_LOGIN", 3L),
        tuple(today.minusDays(1), "AUTH_LOGIN", 2L),
        tuple(today.minusDays(1), "FILE_UPLOADED", 1L));
  }

  @Test
  void recomputingReplacesTheCountInsteadOfAddingToIt() {
    UUID user = insertUser("recompute@example.com");
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    insertEvent(user, "AUTH_LOGIN", today.atTime(12, 0).toInstant(ZoneOffset.UTC));
    runJob(JobType.AUDIT_AGGREGATE);
    assertThat(rollups()).containsExactly(tuple(today, "AUTH_LOGIN", 1L));

    insertEvent(user, "AUTH_LOGIN", today.atTime(13, 0).toInstant(ZoneOffset.UTC));
    runJob(JobType.AUDIT_AGGREGATE);

    assertThat(rollups()).containsExactly(tuple(today, "AUTH_LOGIN", 2L));
  }

  @Test
  void aDayWithoutEventsHasNoRow() {
    insertUser("quiet@example.com");

    runJob(JobType.AUDIT_AGGREGATE);

    assertThat(rollups()).isEmpty();
  }

  @Test
  void eventsOfOtherUsersAreCountedTogether() {
    UUID first = insertUser("first@example.com");
    UUID second = insertUser("second@example.com");
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    insertEvent(first, "FILE_DELETED", today.atTime(9, 0).toInstant(ZoneOffset.UTC));
    insertEvent(second, "FILE_DELETED", today.atTime(10, 0).toInstant(ZoneOffset.UTC));

    runJob(JobType.AUDIT_AGGREGATE);

    assertThat(rollups()).containsExactly(tuple(today, "FILE_DELETED", 2L));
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

  private List<Tuple> rollups() {
    return jdbc.query(
        "SELECT day, action, event_count FROM audit_daily_rollups ORDER BY day, action",
        (resultSet, rowNumber) -> tuple(
            resultSet.getObject("day", LocalDate.class),
            resultSet.getString("action"),
            resultSet.getLong("event_count")));
  }

  private UUID insertUser(String email) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO users (id, email, password_hash, status) VALUES (?, ?, ?, 'ACTIVE')",
        id, email, "$2a$12$not-a-real-hash-used-only-for-schema-tests");
    jdbc.update("INSERT INTO quota_accounts (user_id, quota_bytes) VALUES (?, ?)", id, 1048576L);
    return id;
  }

  private void insertEvent(UUID actor, String action, Instant createdAt) {
    jdbc.update(
        "INSERT INTO audit_events (id, actor_id, action, resource_type, resource_id, metadata, "
            + "created_at) VALUES (?, ?, ?, 'USER', ?, '{}'::jsonb, ?)",
        UUID.randomUUID(), actor, action, actor,
        OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC));
  }
}
