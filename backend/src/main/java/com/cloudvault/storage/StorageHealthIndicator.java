package com.cloudvault.storage;

import com.cloudvault.config.CloudVaultProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;

/**
 * Reports whether the object store answers, so that a deployment which cannot store or serve file
 * content is taken out of rotation instead of failing every upload and download.
 *
 * <p>It exists only where object storage is required at start-up
 * ({@code cloudvault.storage.required-at-startup}); development and tests may run without a store,
 * and there the indicator is absent rather than permanently down. The answer is cached for a few
 * seconds so that several probes a second do not turn into several requests to the store, and the
 * detail carries nothing but the kind of failure — never the endpoint, the bucket or a key.
 */
@Component("storage")
@ConditionalOnProperty(name = "cloudvault.storage.required-at-startup", havingValue = "true")
public class StorageHealthIndicator implements HealthIndicator {

  private static final Duration CACHE_FOR = Duration.ofSeconds(5);

  private final S3Client client;
  private final String bucket;
  private final Clock clock;
  private final AtomicReference<Checked> last = new AtomicReference<>();

  public StorageHealthIndicator(S3Client client, CloudVaultProperties properties, Clock clock) {
    this.client = client;
    this.bucket = properties.storage().bucket();
    this.clock = clock;
  }

  @Override
  public Health health() {
    Instant now = clock.instant();
    Checked checked = last.get();
    if (checked == null || !checked.at().plus(CACHE_FOR).isAfter(now)) {
      checked = check(now);
      last.set(checked);
    }
    return checked.health();
  }

  private Checked check(Instant now) {
    try {
      client.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
      return new Checked(now, Health.up().build());
    } catch (RuntimeException exception) {
      return new Checked(
          now,
          Health.down()
              .withDetail("error", exception.getClass().getSimpleName())
              .build());
    }
  }

  private record Checked(Instant at, Health health) {}
}
