package com.cloudvault.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * The application's own meters, all under the {@code cloudvault.} prefix. Request latency, status
 * counts, JVM statistics and the database pool come from Spring Boot's own instrumentation and are
 * not repeated here.
 *
 * <p>Every tag value is drawn from a fixed set (a job type, a rate-limit scope, an outcome) or is
 * checked against {@link #SAFE_TAG}, so no caller can create unbounded label cardinality. Counters
 * are created when the bean is built where they have no tags and on first use where they have.
 */
@Component
public class CloudVaultMetrics {

  /** Letters, digits, underscore, dot and dash: job type names are upper case, codes lower case. */
  private static final Pattern SAFE_TAG = Pattern.compile("[A-Za-z0-9_.-]{1,64}");

  private final MeterRegistry registry;
  private final Counter uploadsCompleted;
  private final Counter uploadBytes;
  private final Counter sharesCreated;
  private final Counter sharesRevoked;
  private final Counter storageErrors;

  public CloudVaultMetrics(MeterRegistry registry) {
    this.registry = registry;
    this.uploadsCompleted = Counter.builder("cloudvault.uploads.completed")
        .description("Uploads that produced a file or a new version.")
        .register(registry);
    this.uploadBytes = Counter.builder("cloudvault.upload.committed")
        .description("Bytes committed by completed uploads.")
        .baseUnit("bytes")
        .register(registry);
    // Not `cloudvault.shares.created`: the Prometheus registry reserves a trailing `_created` for
    // a counter's creation timestamp and strips it, which would export this as
    // `cloudvault_shares_total` and hide what it counts.
    this.sharesCreated = Counter.builder("cloudvault.shares.creations")
        .description("Shares created, with a person or as a link.")
        .register(registry);
    this.sharesRevoked = Counter.builder("cloudvault.shares.revoked")
        .description("Shares revoked by their creator.")
        .register(registry);
    this.storageErrors = Counter.builder("cloudvault.storage.errors")
        .description("Object-storage failures met on the request path.")
        .register(registry);
  }

  public void uploadCompleted(long bytes) {
    uploadsCompleted.increment();
    uploadBytes.increment(bytes);
  }

  /** @param code the problem code that ended the upload, for example {@code upload.size_mismatch} */
  public void uploadFailed(String code) {
    registry.counter("cloudvault.uploads.failed", "code", tag(code)).increment();
  }

  /**
   * @param type a {@code JobType} name
   * @param outcome {@code done}, {@code failed} or {@code lease_lost}
   */
  public void jobFinished(String type, String outcome) {
    registry.counter("cloudvault.jobs.processed", "type", tag(type), "outcome", tag(outcome))
        .increment();
  }

  /** @param scope the rate-limit scope that rejected the request */
  public void rateLimited(String scope) {
    registry.counter("cloudvault.ratelimit.rejected", "scope", tag(scope)).increment();
  }

  /**
   * @param outcome {@code success}, {@code invalid_credentials}, {@code account_unavailable} or
   *     {@code throttled}
   */
  public void signIn(String outcome) {
    registry.counter("cloudvault.auth.signins", "outcome", tag(outcome)).increment();
  }

  public void shareCreated() {
    sharesCreated.increment();
  }

  public void shareRevoked() {
    sharesRevoked.increment();
  }

  public void storageError() {
    storageErrors.increment();
  }

  /** Keeps a tag value to a bounded, harmless shape; anything unexpected becomes {@code other}. */
  static String tag(String value) {
    return value != null && SAFE_TAG.matcher(value).matches() ? value : "other";
  }
}
