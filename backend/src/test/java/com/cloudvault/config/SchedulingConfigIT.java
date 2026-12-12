package com.cloudvault.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.cloudvault.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.config.ScheduledTaskHolder;

/**
 * The scheduled side of Phase 9, with jobs disabled: the default of the test profile, so no test
 * has a background loop running behind its back. The enabled case is in {@link SchedulingEnabledIT}.
 */
class SchedulingConfigIT extends AbstractIntegrationTest {

  @Autowired
  private ScheduledTaskHolder scheduled;

  @Test
  void nothingIsScheduledWhileJobsAreDisabled() {
    assertThat(scheduled.getScheduledTasks()).isEmpty();
  }
}
