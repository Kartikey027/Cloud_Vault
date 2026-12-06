package com.cloudvault.cache;

import com.cloudvault.config.CloudVaultProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Chooses the metadata cache implementation from configuration. */
@Configuration
public class CacheConfig {

  @Bean
  public MetadataCache metadataCache(
      CloudVaultProperties properties, StringRedisTemplate redis, JsonMapper json) {
    return properties.cache().enabled()
        ? new RedisMetadataCache(redis, json)
        : new NoOpMetadataCache();
  }
}
