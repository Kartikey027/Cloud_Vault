package com.cloudvault.config;

import com.cloudvault.jobs.domain.JobType;
import com.cloudvault.jobs.service.JobService;
import com.cloudvault.jobs.service.JobWorker;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.IntervalTask;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

/**
 * Registers the scheduled tasks. Periodic work is not run here any more: each task only announces
 * its job in the queue, and the worker runs it (Phase 9, ADR-011). That makes an interrupted run
 * retryable and leaves a row that says what happened.
 *
 * <p>The tasks are: the upload-session cleanup and the recycle-bin purge (their intervals are
 * unchanged), orphan reconciliation, checksum extraction, quota repair, audit aggregation, the
 * removal of old finished jobs, and the worker loop itself.
 */
@Configuration
@EnableScheduling
public class SchedulingConfig implements SchedulingConfigurer {

  private final CloudVaultProperties properties;
  private final JobService jobs;
  private final JobWorker worker;

  public SchedulingConfig(CloudVaultProperties properties, JobService jobs, JobWorker worker) {
    this.properties = properties;
    this.jobs = jobs;
    this.worker = worker;
  }

  @Override
  public void configureTasks(ScheduledTaskRegistrar registrar) {
    CloudVaultProperties.Jobs config = properties.jobs();
    if (!config.enabled()) {
      // Tests enqueue jobs and run the worker themselves; nothing may run behind their back.
      return;
    }
    // The scheduler never runs a task at start-up: the first run is one interval away.
    registrar.addFixedDelayTask(new IntervalTask(
        () -> jobs.enqueueNow(JobType.UPLOAD_CLEANUP),
        properties.upload().sweepInterval(),
        properties.upload().sweepInterval()));
    registrar.addFixedDelayTask(new IntervalTask(
        () -> jobs.enqueueNow(JobType.TRASH_PURGE),
        properties.retention().sweepInterval(),
        properties.retention().sweepInterval()));
    registrar.addFixedDelayTask(new IntervalTask(
        () -> jobs.enqueueNow(JobType.ORPHAN_RECONCILE),
        config.reconcileInterval(),
        config.reconcileInterval()));
    registrar.addFixedDelayTask(new IntervalTask(
        () -> jobs.enqueueNow(JobType.CHECKSUM_EXTRACT),
        config.extractInterval(),
        config.extractInterval()));
    registrar.addFixedDelayTask(new IntervalTask(
        () -> jobs.enqueueNow(JobType.QUOTA_REPAIR),
        config.quotaRepairInterval(),
        config.quotaRepairInterval()));
    registrar.addFixedDelayTask(new IntervalTask(
        () -> jobs.enqueueNow(JobType.AUDIT_AGGREGATE),
        config.auditRollupInterval(),
        config.auditRollupInterval()));
    registrar.addFixedDelayTask(new IntervalTask(
        jobs::pruneFinished, config.pruneInterval(), config.pruneInterval()));
    registrar.addFixedDelayTask(new IntervalTask(
        worker::runOnce, config.pollInterval(), config.pollInterval()));
  }
}
