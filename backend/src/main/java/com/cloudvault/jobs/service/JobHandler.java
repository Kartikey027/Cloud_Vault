package com.cloudvault.jobs.service;

import com.cloudvault.jobs.domain.JobType;

/**
 * The work behind one job type. A handler runs outside any transaction, must be idempotent (it may
 * be run twice for the same rows) and should call {@link JobContext#heartbeat()} between items so
 * a long run keeps its lease.
 */
public interface JobHandler {

  JobType type();

  void run(JobContext context);
}
