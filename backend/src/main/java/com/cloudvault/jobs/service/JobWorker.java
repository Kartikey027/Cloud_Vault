package com.cloudvault.jobs.service;

import com.cloudvault.jobs.domain.JobType;
import com.cloudvault.metrics.CloudVaultMetrics;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Runs the jobs. One job at a time, outside any transaction, until nothing is due; several
 * instances share the queue, because a claim is atomic and a job is only ever leased once.
 */
@Service
public class JobWorker {

  private static final Logger log = LoggerFactory.getLogger(JobWorker.class);

  private final JobService jobs;
  private final Map<JobType, JobHandler> handlers;
  private final CloudVaultMetrics metrics;

  public JobWorker(JobService jobs, List<JobHandler> handlers, CloudVaultMetrics metrics) {
    this.jobs = jobs;
    this.metrics = metrics;
    Map<JobType, JobHandler> byType = new EnumMap<>(JobType.class);
    for (JobHandler handler : handlers) {
      if (byType.put(handler.type(), handler) != null) {
        throw new IllegalStateException("Two handlers are registered for " + handler.type());
      }
    }
    this.handlers = Map.copyOf(byType);
  }

  /** Claims and runs jobs until none is due; returns how many ran. */
  public int runOnce() {
    jobs.reapAbandoned();
    int ran = 0;
    Optional<JobClaim> claim;
    while ((claim = jobs.claim()).isPresent()) {
      execute(claim.get());
      ran++;
    }
    return ran;
  }

  /** Runs one claimed job and records its outcome. */
  public void execute(JobClaim claim) {
    JobHandler handler = handlers.get(claim.type());
    if (handler == null) {
      fail(claim, new IllegalStateException("No handler is registered for " + claim.type()));
      metrics.jobFinished(claim.type().name(), "failed");
      return;
    }
    try {
      handler.run(new JobContext(claim, jobs));
      jobs.complete(claim);
      metrics.jobFinished(claim.type().name(), "done");
    } catch (LeaseLostException exception) {
      log.warn("Job {} ({}) was taken over by another worker; its result was discarded",
          claim.id(), claim.type());
      metrics.jobFinished(claim.type().name(), "lease_lost");
    } catch (RuntimeException exception) {
      log.warn("Job {} ({}) failed on attempt {}/{}: {}", claim.id(), claim.type(), claim.attempt(),
          claim.maxAttempts(), exception.toString());
      fail(claim, exception);
      metrics.jobFinished(claim.type().name(), "failed");
    }
  }

  private void fail(JobClaim claim, RuntimeException cause) {
    try {
      jobs.retryOrFail(claim, cause);
    } catch (LeaseLostException exception) {
      log.warn("Job {} ({}) was taken over before its failure could be recorded",
          claim.id(), claim.type());
    }
  }
}
