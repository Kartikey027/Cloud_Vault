package com.cloudvault.config;

import com.cloudvault.upload.service.UploadMaintenanceService;
import java.time.Duration;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.IntervalTask;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

/**
 * Registers the scheduled maintenance tasks. The first one is the upload-session sweeper, which
 * releases the quota held by abandoned uploads and finishes interrupted finalizations. The interval
 * comes from the validated configuration rather than from a string parsed by the scheduler.
 */
@Configuration
@EnableScheduling
public class SchedulingConfig implements SchedulingConfigurer {

  private final CloudVaultProperties properties;
  private final UploadMaintenanceService uploadMaintenance;

  public SchedulingConfig(
      CloudVaultProperties properties, UploadMaintenanceService uploadMaintenance) {
    this.properties = properties;
    this.uploadMaintenance = uploadMaintenance;
  }

  @Override
  public void configureTasks(ScheduledTaskRegistrar registrar) {
    registrar.addFixedDelayTask(new IntervalTask(
        uploadMaintenance::expireStaleSessions,
        properties.upload().sweepInterval(),
        properties.upload().sweepInterval()));
  }

  /** Kept for readability of the interval above; the scheduler never runs a task at start-up. */
  static Duration initialDelay(CloudVaultProperties properties) {
    return properties.upload().sweepInterval();
  }
}
