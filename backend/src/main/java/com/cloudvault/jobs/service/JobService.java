package com.cloudvault.jobs.service;

import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.jobs.domain.JobType;
import com.cloudvault.jobs.repository.JobRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * The queue as the rest of the application sees it: enqueue, claim, and the fenced transitions of
 * a claimed job (ADR-011).
 *
 * <p>Every method is one short statement in its own transaction. A job that is enqueued inside a
 * caller's transaction commits or rolls back with it, so work is never announced for a change that
 * did not happen.
 */
@Service
public class JobService {

  private static final int MAX_ERROR_LENGTH = 1000;

  private final JobRepository jobs;
  private final CloudVaultProperties properties;
  private final Clock clock;

  public JobService(JobRepository jobs, CloudVaultProperties properties, Clock clock) {
    this.jobs = jobs;
    this.properties = properties;
    this.clock = clock;
  }

  /**
   * Adds a job that becomes claimable at {@code runAt}.
   *
   * @return the new job's id, or empty when an unfinished job already holds {@code dedupeKey}
   */
  public Optional<UUID> enqueue(JobType type, String dedupeKey, Instant runAt, int maxAttempts) {
    UUID id = UUID.randomUUID();
    Instant now = clock.instant();
    return jobs.insert(id, type, dedupeKey, maxAttempts, runAt, now)
        ? Optional.of(id)
        : Optional.empty();
  }

  /** Enqueues a periodic job, keyed by its type, unless one of that type is still unfinished. */
  public Optional<UUID> enqueueNow(JobType type) {
    return enqueue(type, type.name(), clock.instant(), properties.jobs().maxAttempts());
  }

  /** Takes the oldest due job and leases it; empty when nothing is due. */
  public Optional<JobClaim> claim() {
    Instant now = clock.instant();
    return jobs.claim(UUID.randomUUID().toString(), now, now.plus(properties.jobs().lease()));
  }

  /** Renews the lease of a job this worker holds. */
  public void heartbeat(JobClaim claim) {
    Instant now = clock.instant();
    if (!jobs.renew(claim.id(), claim.leaseToken(), now, now.plus(properties.jobs().lease()))) {
      throw new LeaseLostException(claim.id());
    }
  }

  /** Marks a job DONE. Fails when the job was taken over, so a stale worker cannot finish it. */
  public void complete(JobClaim claim) {
    if (!jobs.complete(claim.id(), claim.leaseToken(), clock.instant())) {
      throw new LeaseLostException(claim.id());
    }
  }

  /**
   * Records a failed run: the job is retried after a backoff, or failed for good when its attempts
   * are used up. Fails when the job was taken over.
   */
  public void retryOrFail(JobClaim claim, Throwable error) {
    Instant now = clock.instant();
    String message = describe(error);
    boolean updated = claim.attempt() >= claim.maxAttempts()
        ? jobs.fail(claim.id(), claim.leaseToken(), message, now)
        : jobs.retry(
            claim.id(), claim.leaseToken(), now.plus(backoff(claim.attempt())), message, now);
    if (!updated) {
      throw new LeaseLostException(claim.id());
    }
  }

  /** Fails the jobs whose worker died with their attempts used up; returns how many. */
  public int reapAbandoned() {
    return jobs.failAbandoned(clock.instant());
  }

  /** Deletes the finished jobs that are older than the configured retention; returns how many. */
  public int pruneFinished() {
    return jobs.deleteFinishedBefore(clock.instant().minus(properties.jobs().finishedTtl()));
  }

  /** Exponential backoff on the attempt number, capped so a long-failing job still comes back. */
  private Duration backoff(int attempt) {
    CloudVaultProperties.Jobs config = properties.jobs();
    Duration delay = config.retryBase().multipliedBy(1L << Math.min(Math.max(attempt - 1, 0), 20));
    return delay.compareTo(config.retryMax()) > 0 ? config.retryMax() : delay;
  }

  private static String describe(Throwable error) {
    String message = error.getClass().getSimpleName()
        + (error.getMessage() == null ? "" : ": " + error.getMessage());
    return message.length() <= MAX_ERROR_LENGTH ? message : message.substring(0, MAX_ERROR_LENGTH);
  }
}
