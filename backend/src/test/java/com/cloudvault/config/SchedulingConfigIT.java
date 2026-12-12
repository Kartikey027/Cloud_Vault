package com.cloudvault.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.cloudvault.support.AbstractIntegrationTest;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.config.IntervalTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.context.TestPropertySource;

/**
 * The scheduled side of Phase 9: with jobs enabled the periodic work is announced and the worker
 * polls; with jobs disabled — the default of the test profile — nothing is scheduled at all, so no
 * test has a background loop running behind its back.
 */
class SchedulingConfigIT extends AbstractIntegrationTest {

  @Autowired
  private ScheduledTaskHolder scheduled;

  @Autowired
  private CloudVaultProperties properties;

  @Test
  void nothingIsScheduledWhileJobsAreDisabled() {
    assertThat(scheduled.getScheduledTasks()).isEmpty();
  }

  @Test
  @TestPropertySource(properties = "cloudvault.jobs.enabled=true")
  void periodicWorkIsAnnouncedAndTheWorkerPolls() {
    List<IntervalTask> tasks = scheduled.getScheduledTasks().stream()
        .map(ScheduledTask::getTask)
        .filter(IntervalTask.class::isInstance)
        .map(IntervalTask.class::cast)
        .toList();

    // Six jobs, the removal of old finished jobs, and the worker loop.
    assertThat(tasks).hasSize(8);
    assertThat(tasks)
        .extracting(IntervalTask::getInterval)
        .containsExactlyInAnyOrder(
            properties.jobs().pollInterval(),
            properties.upload().sweepInterval(),
            properties.retention().sweepInterval(),
            properties.jobs().reconcileInterval(),
            properties.jobs().extractInterval(),
            properties.jobs().quotaRepairInterval(),
            properties.jobs().auditRollupInterval(),
            properties.jobs().pruneInterval());
    // The scheduler never runs a task at start-up: the first run is one interval away.
    assertThat(tasks)
        .allSatisfy(task -> assertThat(task.getInitialDelay()).isEqualTo(task.getInterval()));
  }
}
