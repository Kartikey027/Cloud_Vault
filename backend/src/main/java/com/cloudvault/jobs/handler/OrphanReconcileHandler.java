package com.cloudvault.jobs.handler;

import com.cloudvault.jobs.domain.JobType;
import com.cloudvault.jobs.service.JobContext;
import com.cloudvault.jobs.service.JobHandler;
import com.cloudvault.jobs.service.StorageReconciliationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Orphan reconciliation: deletes the objects no version row and no live upload session refers to.
 */
@Component
public class OrphanReconcileHandler implements JobHandler {

  private static final Logger log = LoggerFactory.getLogger(OrphanReconcileHandler.class);

  private final StorageReconciliationService reconciliation;

  public OrphanReconcileHandler(StorageReconciliationService reconciliation) {
    this.reconciliation = reconciliation;
  }

  @Override
  public JobType type() {
    return JobType.ORPHAN_RECONCILE;
  }

  @Override
  public void run(JobContext context) {
    int deleted = reconciliation.deleteUnreferencedObjects(context);
    log.info("Orphan reconciliation deleted {} unreferenced object(s)", deleted);
  }
}
