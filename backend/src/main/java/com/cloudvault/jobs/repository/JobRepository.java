package com.cloudvault.jobs.repository;

import com.cloudvault.jobs.domain.JobType;
import com.cloudvault.jobs.service.JobClaim;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * The job queue (ADR-011). States are READY, RUNNING, RETRY, DONE and FAILED; every statement here
 * is one short transaction of its own.
 *
 * <p>A claim hands out a lease: {@code lease_until} says how long it is good for and
 * {@code lease_token} is the fencing token that changes with every claim. Complete, retry, fail
 * and renew all present the token, so a worker whose job was taken over changes nothing.
 */
@Repository
public class JobRepository {

  private static final RowMapper<JobClaim> CLAIM = (resultSet, rowNumber) -> new JobClaim(
      resultSet.getObject("id", UUID.class),
      JobType.valueOf(resultSet.getString("type")),
      resultSet.getInt("attempts"),
      resultSet.getInt("max_attempts"),
      resultSet.getString("lease_token"));

  private final JdbcTemplate jdbc;

  public JobRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Adds a job that becomes claimable at {@code runAt}.
   *
   * @return false when an unfinished job already holds {@code dedupeKey}, in which case nothing
   *     was inserted
   */
  public boolean insert(
      UUID id, JobType type, String dedupeKey, int maxAttempts, Instant runAt, Instant now) {
    return jdbc.update(
        """
        INSERT INTO background_jobs
            (id, type, state, dedupe_key, attempts, max_attempts, next_run_at, created_at, updated_at)
        VALUES (?, ?, 'READY', ?, 0, ?, ?, ?, ?)
        ON CONFLICT (dedupe_key)
            WHERE dedupe_key IS NOT NULL AND state IN ('READY', 'RETRY', 'RUNNING')
        DO NOTHING
        """,
        id, type.name(), dedupeKey, maxAttempts, timestamp(runAt), timestamp(now), timestamp(now)) == 1;
  }

  /**
   * Takes the oldest due job, or a RUNNING job whose lease has expired, and leases it. The row is
   * locked with {@code FOR UPDATE SKIP LOCKED}, so two workers never get the same job and a worker
   * never waits for a row another one is claiming.
   */
  public Optional<JobClaim> claim(String leaseToken, Instant now, Instant leaseUntil) {
    List<JobClaim> claimed = jdbc.query(
        """
        UPDATE background_jobs
           SET state = 'RUNNING',
               lease_token = ?,
               lease_until = ?,
               heartbeat_at = ?,
               attempts = attempts + 1,
               updated_at = ?
         WHERE id IN (
             SELECT id
               FROM background_jobs
              WHERE (state IN ('READY', 'RETRY') AND next_run_at <= ?)
                 OR (state = 'RUNNING' AND lease_until <= ?)
              ORDER BY next_run_at, id
              LIMIT 1
              FOR UPDATE SKIP LOCKED
         )
        RETURNING id, type, attempts, max_attempts, lease_token
        """,
        CLAIM,
        leaseToken,
        timestamp(leaseUntil),
        timestamp(now),
        timestamp(now),
        timestamp(now),
        timestamp(now));
    return claimed.stream().findFirst();
  }

  /**
   * Fails the jobs that ran out of attempts while their worker held them: their lease expired and
   * nobody finished them, so handing them out again would loop forever.
   */
  public int failAbandoned(Instant now) {
    return jdbc.update(
        """
        UPDATE background_jobs
           SET state = 'FAILED',
               last_error = 'The lease expired and no worker finished the job.',
               lease_token = NULL,
               lease_until = NULL,
               finished_at = ?,
               updated_at = ?
         WHERE state = 'RUNNING' AND lease_until <= ? AND attempts >= max_attempts
        """,
        timestamp(now), timestamp(now), timestamp(now));
  }

  public boolean renew(UUID id, String leaseToken, Instant now, Instant leaseUntil) {
    return jdbc.update(
        """
        UPDATE background_jobs
           SET lease_until = ?, heartbeat_at = ?, updated_at = ?
         WHERE id = ? AND state = 'RUNNING' AND lease_token = ?
        """,
        timestamp(leaseUntil), timestamp(now), timestamp(now), id, leaseToken) == 1;
  }

  public boolean complete(UUID id, String leaseToken, Instant now) {
    return jdbc.update(
        """
        UPDATE background_jobs
           SET state = 'DONE',
               lease_token = NULL,
               lease_until = NULL,
               finished_at = ?,
               updated_at = ?
         WHERE id = ? AND state = 'RUNNING' AND lease_token = ?
        """,
        timestamp(now), timestamp(now), id, leaseToken) == 1;
  }

  public boolean retry(UUID id, String leaseToken, Instant nextRunAt, String error, Instant now) {
    return jdbc.update(
        """
        UPDATE background_jobs
           SET state = 'RETRY',
               next_run_at = ?,
               last_error = ?,
               lease_token = NULL,
               lease_until = NULL,
               updated_at = ?
         WHERE id = ? AND state = 'RUNNING' AND lease_token = ?
        """,
        timestamp(nextRunAt), error, timestamp(now), id, leaseToken) == 1;
  }

  public boolean fail(UUID id, String leaseToken, String error, Instant now) {
    return jdbc.update(
        """
        UPDATE background_jobs
           SET state = 'FAILED',
               last_error = ?,
               lease_token = NULL,
               lease_until = NULL,
               finished_at = ?,
               updated_at = ?
         WHERE id = ? AND state = 'RUNNING' AND lease_token = ?
        """,
        error, timestamp(now), timestamp(now), id, leaseToken) == 1;
  }

  public int deleteFinishedBefore(Instant cutoff) {
    return jdbc.update(
        "DELETE FROM background_jobs WHERE state IN ('DONE', 'FAILED') AND finished_at < ?",
        timestamp(cutoff));
  }

  private static OffsetDateTime timestamp(Instant instant) {
    return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
  }
}
