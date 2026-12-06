package com.cloudvault.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ClockConfig {

  /** Single source of time for the application; tests can substitute a fixed or mutable clock. */
  @Bean
  public Clock clock() {
    return Clock.systemUTC();
  }
}
