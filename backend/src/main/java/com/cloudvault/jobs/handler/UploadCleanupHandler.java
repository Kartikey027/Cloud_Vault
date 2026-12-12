package com.cloudvault.jobs.handler;

import com.cloudvault.jobs.domain.JobType;
import com.cloudvault.jobs.service.JobContext;
import com.cloudvault.jobs.service.JobHandler;
import com.cloudvault.jobs.service.StorageReconciliationService;
import com.cloudvault.upload.service.UploadMaintenanceService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Multipart cleanup: expires the upload sessions nobody came back to, finishes the finalizations
 * that were interrupted, and aborts the multipart uploads no live session refers to.
 */
@Component
public class UploadCleanupHandler implements JobHandler {

  private static final Logger log = LoggerFactory.getLogger(UploadCleanupHandler.class);

  private final UploadMaintenanceService maintenance;
  private final StorageReconciliationService reconciliation;

  public UploadCleanupHandler(
      UploadMaintenanceService maintenance, StorageReconciliationService reconciliation) {
    this.maintenance = maintenance;
    this.reconciliation = reconciliation;
  }

  @Override
  public JobType type() {
    return JobType.UPLOAD_CLEANUP;
  }

  @Override
  public void run(JobContext context) {
    int ended = maintenance.expireStaleSessions(context::heartbeat);
    int aborted = reconciliation.abortStrayMultipartUploads(context);
    log.info("Upload cleanup ended {} session(s) and aborted {} stray multipart upload(s)",
        ended, aborted);
  }
}
