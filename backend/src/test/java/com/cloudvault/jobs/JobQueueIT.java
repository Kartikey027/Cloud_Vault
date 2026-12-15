package com.cloudvault.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.jobs.domain.JobType;
import com.cloudvault.jobs.service.JobClaim;
import com.cloudvault.jobs.service.JobContext;
import com.cloudvault.jobs.service.JobHandler;
import com.cloudvault.jobs.service.JobService;
import com.cloudvault.jobs.service.JobWorker;
import com.cloudvault.jobs.service.LeaseLostException;
import com.cloudvault.metrics.CloudVaultMetrics;
import com.cloudvault.support.AbstractIntegrationTest;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The Phase 9 exit gate (PROJECT_SPEC section 12, Workers): a job is handed to exactly one worker,
 * a lease that expires lets another worker take the job over while the first one can no longer
 * change it, a failed run is retried after a backoff and ends as FAILED, and a job that was running
 * when the process died is run again.
 */
class JobQueueIT extends AbstractIntegrationTest {

  @Autowired
  private JobService jobs;

  @Autowired
  private CloudVaultProperties properties;

  private final RecordingHandler handler = new RecordingHandler(JobType.TRASH_PURGE);

  // ---- Tests ---------------------------------------------------------------------------------

  @Test
  void aDueJobIsRunOnceAndRecordedAsDone() {
    UUID id = jobs.enqueueNow(JobType.TRASH_PURGE).orElseThrow();

    assertThat(worker().runOnce()).isEqualTo(1);

    assertThat(handler.attempts).containsExactly(1);
    assertThat(state(id)).isEqualTo("DONE");
    assertThat(attempts(id)).isEqualTo(1);
    assertThat(leaseToken(id)).isNull();
    assertThat(isFinished(id)).isTrue();

    // Nothing is left to do, and the handler is not invoked a second time.
    assertThat(worker().runOnce()).isZero();
    assertThat(handler.attempts).containsExactly(1);
  }

  @Test
  void aJobIsHandedToExactlyOneWorker() {
    UUID id = jobs.enqueueNow(JobType.TRASH_PURGE).orElseThrow();

    JobClaim first = jobs.claim().orElseThrow();
    assertThat(first.id()).isEqualTo(id);
    assertThat(first.type()).isEqualTo(JobType.TRASH_PURGE);
    assertThat(first.attempt()).isEqualTo(1);
    assertThat(first.maxAttempts()).isEqualTo(properties.jobs().maxAttempts());
    assertThat(first.leaseToken()).isNotBlank();

    // While the lease is good for, nobody else gets the job.
    assertThat(jobs.claim()).isEmpty();
    assertThat(state(id)).isEqualTo("RUNNING");

    jobs.complete(first);
    assertThat(state(id)).isEqualTo("DONE");
    assertThat(jobs.claim()).isEmpty();
  }

  @Test
  void twoWorkersPollingAtOnceNeverGetTheSameJob() throws Exception {
    int count = 20;
    for (int index = 0; index < count; index++) {
      assertThat(jobs.enqueue(JobType.TRASH_PURGE, null, Instant.now().minusSeconds(index), 5))
          .isPresent();
    }
    CyclicBarrier start = new CyclicBarrier(2);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    List<UUID> claimed = new ArrayList<>();
    try {
      List<Future<List<UUID>>> futures = new ArrayList<>();
      for (int index = 0; index < 2; index++) {
        futures.add(pool.submit(() -> {
          start.await(10, TimeUnit.SECONDS);
          List<UUID> ids = new ArrayList<>();
          Optional<JobClaim> claim;
          while ((claim = jobs.claim()).isPresent()) {
            ids.add(claim.get().id());
            jobs.complete(claim.get());
          }
          return ids;
        }));
      }
      for (Future<List<UUID>> future : futures) {
        claimed.addAll(future.get(30, TimeUnit.SECONDS));
      }
    } finally {
      pool.shutdownNow();
    }

    assertThat(claimed).hasSize(count).doesNotHaveDuplicates();
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM background_jobs WHERE state = 'DONE' AND attempts = 1",
        Integer.class)).isEqualTo(count);
  }

  @Test
  void aWorkerWhoseLeaseExpiredCannotChangeAJobAnotherWorkerTookOver() {
    UUID id = jobs.enqueueNow(JobType.TRASH_PURGE).orElseThrow();
    JobClaim first = jobs.claim().orElseThrow();

    expireLease(id);
    JobClaim second = jobs.claim().orElseThrow();

    assertThat(second.id()).isEqualTo(id);
    assertThat(second.attempt()).isEqualTo(2);
    assertThat(second.leaseToken()).isNotEqualTo(first.leaseToken());

    assertThatThrownBy(() -> jobs.complete(first)).isInstanceOf(LeaseLostException.class);
    assertThatThrownBy(() -> jobs.heartbeat(first)).isInstanceOf(LeaseLostException.class);
    assertThatThrownBy(() -> jobs.retryOrFail(first, new IllegalStateException("too late")))
        .isInstanceOf(LeaseLostException.class);

    // None of the stale worker's calls changed anything.
    assertThat(state(id)).isEqualTo("RUNNING");
    assertThat(leaseToken(id)).isEqualTo(second.leaseToken());
    assertThat(lastError(id)).isNull();

    jobs.complete(second);
    assertThat(state(id)).isEqualTo("DONE");
    assertThat(attempts(id)).isEqualTo(2);
  }

  @Test
  void aHeartbeatKeepsALongRunningJob() {
    UUID id = jobs.enqueueNow(JobType.TRASH_PURGE).orElseThrow();
    JobClaim claim = jobs.claim().orElseThrow();
    jdbc.update(
        "UPDATE background_jobs SET lease_until = now() + interval '1 second' WHERE id = ?", id);

    jobs.heartbeat(claim);

    assertThat(jdbc.queryForObject(
        "SELECT lease_until > now() + interval '1 minute' FROM background_jobs WHERE id = ?",
        Boolean.class, id)).isTrue();
    assertThat(jobs.claim()).isEmpty();
    jobs.complete(claim);
  }

  @Test
  void aLostLeaseEndsTheRunAndRecordsNothing() {
    UUID id = jobs.enqueueNow(JobType.TRASH_PURGE).orElseThrow();
    JobClaim first = jobs.claim().orElseThrow();
    handler.behaviour = context -> {
      // Another worker takes the job over while this one is still busy with it.
      expireLease(id);
      jobs.claim().orElseThrow();
      context.heartbeat();
    };

    worker().execute(first);

    // The stale worker neither completed nor failed the job: it still belongs to the new worker.
    assertThat(state(id)).isEqualTo("RUNNING");
    assertThat(lastError(id)).isNull();
    assertThat(attempts(id)).isEqualTo(2);
  }

  @Test
  void aFailedRunComesBackAfterABackoff() {
    UUID id = jobs.enqueueNow(JobType.TRASH_PURGE).orElseThrow();
    handler.behaviour = context -> {
      throw new IllegalStateException("boom");
    };

    assertThat(worker().runOnce()).isEqualTo(1);

    assertThat(state(id)).isEqualTo("RETRY");
    assertThat(attempts(id)).isEqualTo(1);
    assertThat(lastError(id)).isEqualTo("IllegalStateException: boom");
    assertThat(leaseToken(id)).isNull();
    assertThat(isFinished(id)).isFalse();
    assertThat(delaySeconds(id)).isBetween(4.9, 5.1);

    // Not before its time.
    assertThat(worker().runOnce()).isZero();
    assertThat(handler.attempts).containsExactly(1);

    makeDue(id);
    handler.behaviour = context -> {};
    assertThat(worker().runOnce()).isEqualTo(1);

    assertThat(handler.attempts).containsExactly(1, 2);
    assertThat(state(id)).isEqualTo("DONE");
    // The earlier failure stays on the row as the record of what happened.
    assertThat(lastError(id)).isEqualTo("IllegalStateException: boom");
  }

  @Test
  void theBackoffDoublesPerAttemptAndIsCapped() {
    assertThat(backoffAfterAttempt(1)).isBetween(4.9, 5.1);
    assertThat(backoffAfterAttempt(2)).isBetween(9.9, 10.1);
    assertThat(backoffAfterAttempt(3)).isBetween(19.9, 20.1);
    assertThat(backoffAfterAttempt(8)).isBetween(299.9, 300.1);
  }

  @Test
  void aJobThatUsedUpItsAttemptsFailsForGood() {
    UUID id = jobs.enqueue(JobType.TRASH_PURGE, null, Instant.now(), 2).orElseThrow();
    handler.behaviour = context -> {
      throw new IllegalStateException("still broken");
    };

    assertThat(worker().runOnce()).isEqualTo(1);
    assertThat(state(id)).isEqualTo("RETRY");
    makeDue(id);
    assertThat(worker().runOnce()).isEqualTo(1);

    assertThat(handler.attempts).containsExactly(1, 2);
    assertThat(state(id)).isEqualTo("FAILED");
    assertThat(lastError(id)).isEqualTo("IllegalStateException: still broken");
    assertThat(isFinished(id)).isTrue();

    // A failed job is never handed out again.
    assertThat(jobs.claim()).isEmpty();
    assertThat(worker().runOnce()).isZero();
    assertThat(handler.attempts).containsExactly(1, 2);
  }

  @Test
  void aJobThatWasRunningWhenTheProcessDiedIsRunAgain() {
    UUID id = jobs.enqueueNow(JobType.TRASH_PURGE).orElseThrow();
    JobClaim abandoned = jobs.claim().orElseThrow();
    // The worker dies here: nothing completes the job.

    // Its lease is still good for, so nobody picks the job up...
    assertThat(jobs.claim()).isEmpty();
    assertThat(jobs.reapAbandoned()).isZero();

    // ...until it expires. Then the job is simply run again, one attempt further.
    expireLease(id);
    assertThat(worker().runOnce()).isEqualTo(1);

    assertThat(handler.attempts).containsExactly(2);
    assertThat(state(id)).isEqualTo("DONE");
    assertThat(attempts(id)).isEqualTo(2);
    assertThat(leaseToken(id)).isNull();
    assertThat(abandoned.leaseToken()).isNotBlank();
  }

  @Test
  void aJobWhoseWorkerDiedOnItsLastAttemptIsFailedInsteadOfLooping() {
    UUID id = jobs.enqueue(JobType.TRASH_PURGE, null, Instant.now(), 1).orElseThrow();
    jobs.claim().orElseThrow();
    expireLease(id);

    assertThat(jobs.reapAbandoned()).isEqualTo(1);

    assertThat(state(id)).isEqualTo("FAILED");
    assertThat(lastError(id)).contains("lease expired");
    assertThat(worker().runOnce()).isZero();
    assertThat(handler.attempts).isEmpty();
  }

  @Test
  void aJobWithoutAHandlerFailsInsteadOfWaitingForever() {
    UUID id = jobs.enqueueNow(JobType.QUOTA_REPAIR).orElseThrow();

    assertThat(worker().runOnce()).isEqualTo(1);

    assertThat(state(id)).isEqualTo("RETRY");
    assertThat(lastError(id))
        .isEqualTo("IllegalStateException: No handler is registered for QUOTA_REPAIR");
  }

  @Test
  void aPeriodicJobIsAnnouncedOnceWhileItIsUnfinished() {
    assertThat(jobs.enqueueNow(JobType.QUOTA_REPAIR)).isPresent();
    assertThat(jobs.enqueueNow(JobType.QUOTA_REPAIR)).isEmpty();
    assertThat(rowCount()).isEqualTo(1);

    JobClaim claim = jobs.claim().orElseThrow();
    assertThat(claim.type()).isEqualTo(JobType.QUOTA_REPAIR);
    assertThat(jobs.enqueueNow(JobType.QUOTA_REPAIR)).isEmpty();
    // Another type has another key.
    assertThat(jobs.enqueueNow(JobType.AUDIT_AGGREGATE)).isPresent();
    jobs.complete(claim);

    // Finished, the key is free again: the next period announces a new job.
    assertThat(jobs.enqueueNow(JobType.QUOTA_REPAIR)).isPresent();
    assertThat(rowCount()).isEqualTo(3);

    // A job without a key is never deduplicated.
    assertThat(jobs.enqueue(JobType.QUOTA_REPAIR, null, Instant.now(), 5)).isPresent();
    assertThat(jobs.enqueue(JobType.QUOTA_REPAIR, null, Instant.now(), 5)).isPresent();
  }

  @Test
  void aJobIsNotClaimedBeforeItsTime() {
    UUID id = jobs.enqueue(JobType.TRASH_PURGE, null, Instant.now().plusSeconds(3600), 5)
        .orElseThrow();

    assertThat(jobs.claim()).isEmpty();
    assertThat(state(id)).isEqualTo("READY");

    makeDue(id);
    assertThat(jobs.claim()).isPresent();
  }

  @Test
  void finishedJobsAreDeletedAfterTheirRetention() {
    UUID done = jobs.enqueue(JobType.TRASH_PURGE, null, Instant.now().minusSeconds(4), 5)
        .orElseThrow();
    UUID failed = jobs.enqueue(JobType.QUOTA_REPAIR, null, Instant.now().minusSeconds(3), 1)
        .orElseThrow();
    UUID running = jobs.enqueue(JobType.AUDIT_AGGREGATE, null, Instant.now().minusSeconds(2), 5)
        .orElseThrow();
    UUID fresh = jobs.enqueue(JobType.UPLOAD_CLEANUP, null, Instant.now().minusSeconds(1), 5)
        .orElseThrow();

    // Claims come in the order the jobs were announced.
    JobClaim first = jobs.claim().orElseThrow();
    jobs.complete(first);
    JobClaim second = jobs.claim().orElseThrow();
    jobs.retryOrFail(second, new IllegalStateException("boom"));
    JobClaim third = jobs.claim().orElseThrow();
    JobClaim fourth = jobs.claim().orElseThrow();
    jobs.complete(fourth);

    assertThat(first.id()).isEqualTo(done);
    assertThat(second.id()).isEqualTo(failed);
    assertThat(third.id()).isEqualTo(running);
    assertThat(fourth.id()).isEqualTo(fresh);
    jdbc.update(
        "UPDATE background_jobs SET finished_at = now() - interval '8 days' WHERE id IN (?, ?)",
        done, failed);

    assertThat(jobs.pruneFinished()).isEqualTo(2);

    // The job that is still running and the one that only just finished are kept.
    assertThat(state(running)).isEqualTo("RUNNING");
    assertThat(state(fresh)).isEqualTo("DONE");
    assertThat(rowCount()).isEqualTo(2);
  }

  @Test
  void anErrorMessageIsCutToWhatTheColumnHolds() {
    UUID id = jobs.enqueue(JobType.TRASH_PURGE, null, Instant.now(), 5).orElseThrow();
    JobClaim claim = jobs.claim().orElseThrow();

    jobs.retryOrFail(claim, new IllegalStateException("x".repeat(5000)));

    assertThat(lastError(id)).hasSize(1000);
  }

  // ---- Helpers -------------------------------------------------------------------------------

  private JobWorker worker() {
    return new JobWorker(jobs, List.of(handler), new CloudVaultMetrics(new SimpleMeterRegistry()));
  }

  /** Fails a job on the given attempt and returns the delay before its next run, in seconds. */
  private double backoffAfterAttempt(int attempt) {
    UUID id = jobs.enqueue(JobType.TRASH_PURGE, null, Instant.now(), 10).orElseThrow();
    jdbc.update("UPDATE background_jobs SET attempts = ? WHERE id = ?", attempt - 1, id);
    JobClaim claim = jobs.claim().orElseThrow();
    assertThat(claim.attempt()).isEqualTo(attempt);
    jobs.retryOrFail(claim, new IllegalStateException("boom"));
    return delaySeconds(id);
  }

  private String state(UUID id) {
    return jdbc.queryForObject("SELECT state FROM background_jobs WHERE id = ?", String.class, id);
  }

  private int attempts(UUID id) {
    return jdbc.queryForObject(
        "SELECT attempts FROM background_jobs WHERE id = ?", Integer.class, id);
  }

  private String leaseToken(UUID id) {
    return jdbc.queryForObject(
        "SELECT lease_token FROM background_jobs WHERE id = ?", String.class, id);
  }

  private String lastError(UUID id) {
    return jdbc.queryForObject(
        "SELECT last_error FROM background_jobs WHERE id = ?", String.class, id);
  }

  private boolean isFinished(UUID id) {
    return Boolean.TRUE.equals(jdbc.queryForObject(
        "SELECT finished_at IS NOT NULL FROM background_jobs WHERE id = ?", Boolean.class, id));
  }

  private int rowCount() {
    return jdbc.queryForObject("SELECT count(*) FROM background_jobs", Integer.class);
  }

  private double delaySeconds(UUID id) {
    Double seconds = jdbc.queryForObject(
        "SELECT extract(epoch FROM (next_run_at - updated_at))::double precision "
            + "FROM background_jobs WHERE id = ?",
        Double.class, id);
    return seconds == null ? -1 : seconds;
  }

  private void expireLease(UUID id) {
    jdbc.update(
        "UPDATE background_jobs SET lease_until = now() - interval '1 second' WHERE id = ?", id);
  }

  private void makeDue(UUID id) {
    jdbc.update(
        "UPDATE background_jobs SET next_run_at = now() - interval '1 second' WHERE id = ?", id);
  }

  /** A handler that records the attempts it saw and does whatever the test tells it to. */
  private static final class RecordingHandler implements JobHandler {

    private final JobType type;
    private final List<Integer> attempts = new CopyOnWriteArrayList<>();
    private volatile Consumer<JobContext> behaviour = context -> {};

    private RecordingHandler(JobType type) {
      this.type = type;
    }

    @Override
    public JobType type() {
      return type;
    }

    @Override
    public void run(JobContext context) {
      attempts.add(context.attempt());
      behaviour.accept(context);
    }
  }
}
