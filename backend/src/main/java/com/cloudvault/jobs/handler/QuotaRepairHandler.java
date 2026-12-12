package com.cloudvault.jobs.handler;

import com.cloudvault.jobs.domain.JobType;
import com.cloudvault.jobs.service.JobContext;
import com.cloudvault.jobs.service.JobHandler;
import com.cloudvault.jobs.service.QuotaRepairService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Quota repair: recomputes the quota counters from the rows. */
@Component
public class QuotaRepairHandler implements JobHandler {

  private static final Logger log = LoggerFactory.getLogger(QuotaRepairHandler.class);

  private final QuotaRepairService quotaRepair;

  public QuotaRepairHandler(QuotaRepairService quotaRepair) {
    this.quotaRepair = quotaRepair;
  }

  @Override
  public JobType type() {
    return JobType.QUOTA_REPAIR;
  }

  @Override
  public void run(JobContext context) {
    int repaired = quotaRepair.repair(context);
    log.info("Quota repair corrected {} account(s)", repaired);
  }
}
