package com.cloudvault.config;

import com.cloudvault.storage.S3StorageProvider;
import com.cloudvault.storage.StorageProvider;
import java.net.URI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * Wires the object-storage adapter. Credentials exist only in these beans and in the signed URLs
 * the presigner produces; they are never serialised into an API response.
 */
@Configuration
public class StorageConfig {

  private static final Logger log = LoggerFactory.getLogger(StorageConfig.class);

  @Bean
  public S3Client s3Client(CloudVaultProperties properties) {
    CloudVaultProperties.Storage storage = properties.storage();
    S3ClientBuilder builder = S3Client.builder()
        .region(Region.of(storage.region()))
        .credentialsProvider(credentials(storage))
        .forcePathStyle(storage.pathStyle());
    if (StringUtils.hasText(storage.endpoint())) {
      builder.endpointOverride(URI.create(storage.endpoint()));
    }
    return builder.build();
  }

  @Bean
  public S3Presigner s3Presigner(CloudVaultProperties properties) {
    CloudVaultProperties.Storage storage = properties.storage();
    S3Presigner.Builder builder = S3Presigner.builder()
        .region(Region.of(storage.region()))
        .credentialsProvider(credentials(storage))
        .serviceConfiguration(S3Configuration.builder()
            .pathStyleAccessEnabled(storage.pathStyle())
            .build());
    String endpoint = StringUtils.hasText(storage.publicEndpoint())
        ? storage.publicEndpoint()
        : storage.endpoint();
    if (StringUtils.hasText(endpoint)) {
      builder.endpointOverride(URI.create(endpoint));
    }
    return builder.build();
  }

  @Bean
  public StorageProvider storageProvider(
      S3Client client, S3Presigner presigner, CloudVaultProperties properties) {
    return new S3StorageProvider(
        client, presigner, properties.storage().bucket(), properties.storage().region());
  }

  /** Creates or verifies the bucket at start-up. */
  @Bean
  public ApplicationRunner storageBucketInitializer(
      StorageProvider storageProvider, CloudVaultProperties properties) {
    return args -> {
      if (!properties.storage().autoCreateBucket()) {
        return;
      }
      try {
        storageProvider.ensureBucket();
        log.info("Object storage bucket '{}' is ready", properties.storage().bucket());
      } catch (RuntimeException exception) {
        if (properties.storage().requiredAtStartup()) {
          throw exception;
        }
        // Development and tests may run without an object store; uploads then fail with 503.
        log.warn("Object storage is not reachable at start-up: {}", exception.getMessage());
      }
    };
  }

  private static StaticCredentialsProvider credentials(CloudVaultProperties.Storage storage) {
    return StaticCredentialsProvider.create(
        AwsBasicCredentials.create(storage.accessKey(), storage.secretKey()));
  }
}
