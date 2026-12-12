package com.cloudvault.jobs.service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Counts the audit events per UTC day and action. The last two days are recomputed on every run,
 * so today's count follows new events and yesterday's is corrected if an event arrived late. A
 * recompute is idempotent by construction: nothing is incremented.
 */
@Service
public class AuditRollupService {

  private static final int DAYS = 2;

  private final JdbcTemplate jdbc;
  private final Clock clock;

  public AuditRollupService(JdbcTemplate jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  /** Recomputes the rollups; returns the number of rows written. */
  public int rollUp(JobContext context) {
    LocalDate today = LocalDate.now(clock);
    OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    int rows = 0;
    for (int daysAgo = DAYS - 1; daysAgo >= 0; daysAgo--) {
      context.heartbeat();
      LocalDate day = today.minusDays(daysAgo);
      rows += jdbc.update(
          """
          INSERT INTO audit_daily_rollups (day, action, event_count, updated_at)
          SELECT (created_at AT TIME ZONE 'UTC')::date, action, count(*), ?
            FROM audit_events
           WHERE created_at >= ? AND created_at < ?
           GROUP BY 1, 2
          ON CONFLICT (day, action) DO UPDATE
              SET event_count = EXCLUDED.event_count, updated_at = EXCLUDED.updated_at
          """,
          now,
          day.atStartOfDay(ZoneOffset.UTC).toOffsetDateTime(),
          day.plusDays(1).atStartOfDay(ZoneOffset.UTC).toOffsetDateTime());
    }
    return rows;
  }
}
