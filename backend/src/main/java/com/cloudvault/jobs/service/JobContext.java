package com.cloudvault.jobs.service;

import com.cloudvault.jobs.domain.JobType;
import java.util.UUID;

/** What a handler knows about the job it is running. */
public final class JobContext {

  private final JobClaim claim;
  private final JobService jobs;

  JobContext(JobClaim claim, JobService jobs) {
    this.claim = claim;
    this.jobs = jobs;
  }

  public UUID id() {
    return claim.id();
  }

  public JobType type() {
    return claim.type();
  }

  /** 1 for the first run of a job. */
  public int attempt() {
    return claim.attempt();
  }

  /**
   * Renews the lease. Throws {@link LeaseLostException} when another worker has taken the job over,
   * which must end the run.
   */
  public void heartbeat() {
    jobs.heartbeat(claim);
  }
}
