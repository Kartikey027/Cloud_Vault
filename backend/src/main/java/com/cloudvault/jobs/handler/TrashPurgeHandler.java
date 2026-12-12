package com.cloudvault.jobs.handler;

import com.cloudvault.jobs.domain.JobType;
import com.cloudvault.jobs.service.JobContext;
import com.cloudvault.jobs.service.JobHandler;
import com.cloudvault.retention.RetentionService;
import org.springframework.stereotype.Component;

/**
 * Deleted-object purge: removes what has been in the recycle bin longer than the retention window.
 * The sweep itself is unchanged; running it as a job makes an interrupted run retryable.
 */
@Component
public class TrashPurgeHandler implements JobHandler {

  private final RetentionService retention;

  public TrashPurgeHandler(RetentionService retention) {
    this.retention = retention;
  }

  @Override
  public JobType type() {
    return JobType.TRASH_PURGE;
  }

  @Override
  public void run(JobContext context) {
    retention.purgeExpired(context::heartbeat);
  }
}
