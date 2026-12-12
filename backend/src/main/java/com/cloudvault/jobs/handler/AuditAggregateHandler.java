package com.cloudvault.jobs.handler;

import com.cloudvault.jobs.domain.JobType;
import com.cloudvault.jobs.service.AuditRollupService;
import com.cloudvault.jobs.service.JobContext;
import com.cloudvault.jobs.service.JobHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Audit aggregation: recomputes the per-day, per-action counts. */
@Component
public class AuditAggregateHandler implements JobHandler {

  private static final Logger log = LoggerFactory.getLogger(AuditAggregateHandler.class);

  private final AuditRollupService rollups;

  public AuditAggregateHandler(AuditRollupService rollups) {
    this.rollups = rollups;
  }

  @Override
  public JobType type() {
    return JobType.AUDIT_AGGREGATE;
  }

  @Override
  public void run(JobContext context) {
    int rows = rollups.rollUp(context);
    log.info("Audit aggregation wrote {} rollup row(s)", rows);
  }
}
