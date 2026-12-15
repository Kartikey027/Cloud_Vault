package com.cloudvault.hardening;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractStorageIntegrationTest;
import com.cloudvault.support.TestStorage;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * Where object storage is required, health and readiness say whether it answers. The configuration
 * mirrors the production profile: the indicator exists and the readiness group includes it.
 */
@TestPropertySource(properties = {
    "cloudvault.storage.required-at-startup=true",
    "management.endpoint.health.group.readiness.include=readinessState,db,storage"
})
class StorageHealthIT extends AbstractStorageIntegrationTest {

  /**
   * Where object storage is required the context fails to start without a store, which happens
   * before the per-test assumption of the base class can skip anything. This one runs first.
   */
  @BeforeAll
  static void requireObjectStorage() {
    Assumptions.assumeTrue(
        TestStorage.isAvailable(), "Docker is unavailable; object-storage tests are skipped");
  }

  @Test
  void healthAndReadinessIncludeObjectStorage() throws Exception {
    mvc.perform(get("/actuator/health"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UP"))
        .andExpect(jsonPath("$.components.storage.status").value("UP"));

    mvc.perform(get("/actuator/health/readiness"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UP"))
        .andExpect(jsonPath("$.components.storage.status").value("UP"));
  }
}
