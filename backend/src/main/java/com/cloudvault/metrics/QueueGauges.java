package com.cloudvault.metrics;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Queue depth, read from PostgreSQL when a scrape asks for it. The job table only ever holds the
 * unfinished jobs plus a week of finished ones, so the count is cheap; a database that cannot be
 * reached makes the gauge report nothing rather than fail the whole scrape.
 */
@Component
public class QueueGauges {

  private static final Logger log = LoggerFactory.getLogger(QueueGauges.class);

  private final JdbcTemplate jdbc;

  public QueueGauges(JdbcTemplate jdbc, MeterRegistry registry) {
    this.jdbc = jdbc;
    Gauge.builder("cloudvault.jobs.unfinished", this, QueueGauges::unfinishedJobs)
        .description("Background jobs that are ready, waiting for a retry or running.")
        .register(registry);
  }

  private double unfinishedJobs() {
    try {
      Long count = jdbc.queryForObject(
          "SELECT count(*) FROM background_jobs WHERE state IN ('READY', 'RETRY', 'RUNNING')",
          Long.class);
      return count == null ? 0d : count;
    } catch (RuntimeException exception) {
      log.debug("The job queue gauge could not be read", exception);
      return Double.NaN;
    }
  }
}
