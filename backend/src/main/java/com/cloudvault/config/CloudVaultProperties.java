package com.cloudvault.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * All application configuration lives under the {@code cloudvault.*} namespace and is validated at
 * start-up, so a missing or nonsensical value fails fast instead of at the first request.
 */
@Validated
@ConfigurationProperties(prefix = "cloudvault")
public record CloudVaultProperties(
    @NotNull @Valid Security security,
    @NotNull @Valid Quota quota,
    @NotNull @Valid Drive drive,
    @NotNull @Valid Storage storage,
    @NotNull @Valid Upload upload,
    @NotNull @Valid Cache cache,
    @NotNull @Valid RateLimit rateLimit,
    @NotNull @Valid Share share,
    @NotNull @Valid Retention retention,
    @NotNull @Valid Jobs jobs) {

  public record Security(
      @NotNull @Valid Jwt jwt,
      @NotNull @Valid RefreshCookie refreshCookie,
      @NotNull @Valid Cors cors,
      @NotNull @Valid SignInThrottle signInThrottle) {}

  public record Jwt(
      @NotBlank String secret,
      @NotBlank String issuer,
      @NotNull Duration accessTokenTtl) {}

  public record RefreshCookie(
      @NotBlank String name,
      @NotBlank String path,
      boolean secure,
      @NotBlank String sameSite,
      @NotNull Duration ttl) {}

  public record Cors(List<String> allowedOrigins) {}

  /**
   * Failed sign-in attempts allowed per e-mail address and source address within {@code window}
   * before further attempts are refused; {@code maxEntries} bounds how many callers are tracked
   * (see {@code SignInThrottle}).
   */
  public record SignInThrottle(
      boolean enabled,
      @Positive int maxFailures,
      @NotNull Duration window,
      @Positive int maxEntries) {}

  public record Quota(@Positive long defaultBytes) {}

  /**
   * Listing and naming limits. {@code maxDepth} is how many levels of folders a tree may have; a
   * folder in the root is level 1.
   */
  public record Drive(
      @Positive int defaultPageSize,
      @Positive int maxPageSize,
      @Positive int maxNameLength,
      @Positive int maxSearchLength,
      @Positive int maxDepth) {}

  /**
   * Object storage (Phase 4). {@code endpoint} is empty for AWS S3, where the SDK derives the
   * endpoints from the region. {@code publicEndpoint} is the address browsers use for presigned
   * URLs; it defaults to {@code endpoint}.
   */
  public record Storage(
      String endpoint,
      String publicEndpoint,
      @NotBlank String region,
      @NotBlank String bucket,
      @NotBlank String accessKey,
      @NotBlank String secretKey,
      boolean pathStyle,
      boolean autoCreateBucket,
      boolean requiredAtStartup,
      @NotNull Duration presignTtl) {}

  /**
   * Upload limits (Phase 5). {@code minChunkSize} is the 5 MiB minimum that S3 enforces for every
   * part but the last.
   */
  public record Upload(
      @Positive long defaultChunkSize,
      @Positive long minChunkSize,
      @Positive long maxChunkSize,
      @Positive int maxParts,
      @Positive long maxFileSize,
      @NotNull Duration sessionTtl,
      @Positive int maxActivePerUser,
      @NotNull Duration partPresignTtl,
      @NotNull Duration sweepInterval,
      @NotBlank String defaultContentType,
      boolean coordinationEnabled,
      @NotNull Duration coordinationTtl) {}

  /** Metadata cache (Phase 6). Cache-aside; PostgreSQL stays authoritative. */
  public record Cache(boolean enabled, @NotNull Duration listingTtl) {}

  /**
   * Rate limiting (Phase 6). Each policy is a fixed window per caller: {@code limit} requests per
   * {@code window}. {@code api} covers every authenticated endpoint that has no narrower policy;
   * {@code shareLink} covers the public link endpoints, which are called without a token.
   */
  public record RateLimit(
      boolean enabled,
      @NotNull @Valid Policy api,
      @NotNull @Valid Policy auth,
      @NotNull @Valid Policy upload,
      @NotNull @Valid Policy uploadPart,
      @NotNull @Valid Policy shareLink) {

    public record Policy(@Positive int limit, @NotNull Duration window) {}
  }

  /**
   * Sharing (Phase 7). A link share gets {@code defaultLinkTtl} when the creator gives no
   * expiry; a share with a user never expires unless it is given one. No share may live longer
   * than {@code maxTtl}.
   */
  public record Share(@NotNull Duration defaultLinkTtl, @NotNull Duration maxTtl) {}
  /**
   * Recycle bin (Phase 8). A soft-deleted item stays restorable for {@code trashTtl} and is then
   * purged; the sweeper runs every {@code sweepInterval} and looks at {@code batchSize} items.
   */
  public record Retention(
      @NotNull Duration trashTtl, @NotNull Duration sweepInterval, @Positive int batchSize) {}

  /**
   * Background jobs (Phase 9). With {@code enabled} the periodic work is enqueued and a worker
   * polls the queue every {@code pollInterval}. A claim is good for {@code lease} unless the
   * handler renews it; a failure is retried after {@code retryBase} doubled per attempt, up to
   * {@code retryMax}, until {@code maxAttempts} is used up. Objects and multipart uploads younger
   * than {@code orphanGrace} are never reclaimed. Finished jobs are deleted after
   * {@code finishedTtl}, and a handler looks at {@code batchSize} rows per run.
   */
  public record Jobs(
      boolean enabled,
      @NotNull Duration pollInterval,
      @NotNull Duration lease,
      @Positive int maxAttempts,
      @NotNull Duration retryBase,
      @NotNull Duration retryMax,
      @NotNull Duration finishedTtl,
      @NotNull Duration orphanGrace,
      @NotNull Duration reconcileInterval,
      @NotNull Duration extractInterval,
      @NotNull Duration quotaRepairInterval,
      @NotNull Duration auditRollupInterval,
      @NotNull Duration pruneInterval,
      @Positive int batchSize) {}
}
