package com.cloudvault.upload.config;

import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.upload.service.NoOpUploadCoordination;
import com.cloudvault.upload.service.RedisUploadCoordination;
import com.cloudvault.upload.service.UploadCoordination;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/** Chooses the upload coordination implementation from configuration. */
@Configuration
public class UploadConfig {

  @Bean
  public UploadCoordination uploadCoordination(
      CloudVaultProperties properties, StringRedisTemplate redis, Clock clock) {
    return properties.upload().coordinationEnabled()
        ? new RedisUploadCoordination(redis, properties.upload().coordinationTtl(), clock)
        : new NoOpUploadCoordination();
  }
}
