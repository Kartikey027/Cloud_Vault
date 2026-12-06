package com.cloudvault.config;

import com.cloudvault.retention.RetentionService;
import com.cloudvault.upload.service.UploadMaintenanceService;
import java.time.Duration;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.IntervalTask;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

/**
 * Registers the scheduled maintenance tasks: the upload-session sweeper, which releases the quota
 * held by abandoned uploads and finishes interrupted finalizations, and the recycle-bin sweep,
 * which purges what has been deleted for longer than the retention window (Phase 8). The intervals
 * come from the validated configuration rather than from strings parsed by the scheduler.
 */
@Configuration
@EnableScheduling
public class SchedulingConfig implements SchedulingConfigurer {

  private final CloudVaultProperties properties;
  private final UploadMaintenanceService uploadMaintenance;
  private final RetentionService retention;

  public SchedulingConfig(
      CloudVaultProperties properties,
      UploadMaintenanceService uploadMaintenance,
      RetentionService retention) {
    this.properties = properties;
    this.uploadMaintenance = uploadMaintenance;
    this.retention = retention;
  }

  @Override
  public void configureTasks(ScheduledTaskRegistrar registrar) {
    registrar.addFixedDelayTask(new IntervalTask(
        uploadMaintenance::expireStaleSessions,
        properties.upload().sweepInterval(),
        properties.upload().sweepInterval()));
    registrar.addFixedDelayTask(new IntervalTask(
        retention::purgeExpired,
        properties.retention().sweepInterval(),
        properties.retention().sweepInterval()));
  }

  /** Kept for readability of the interval above; the scheduler never runs a task at start-up. */
  static Duration initialDelay(CloudVaultProperties properties) {
    return properties.upload().sweepInterval();
  }
}
