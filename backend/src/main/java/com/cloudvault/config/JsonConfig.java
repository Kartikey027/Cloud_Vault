package com.cloudvault.config;

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.DeserializationFeature;

@Configuration
public class JsonConfig {

  /**
   * The API rejects unknown request fields instead of silently ignoring them, so a misspelled field
   * in a PATCH body cannot quietly do nothing.
   */
  @Bean
  public JsonMapperBuilderCustomizer strictJsonMapper() {
    return builder -> builder.enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
  }
}
