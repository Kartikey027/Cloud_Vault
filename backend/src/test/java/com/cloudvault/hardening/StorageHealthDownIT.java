package com.cloudvault.hardening;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * An object store that cannot be reached takes health and readiness down, so a deployment stops
 * sending it traffic; liveness stays up, because the process itself is fine and a restart would
 * not help. Port 1 on the loopback interface refuses connections at once.
 */
@TestPropertySource(properties = {
    "cloudvault.storage.required-at-startup=true",
    "cloudvault.storage.auto-create-bucket=false",
    "cloudvault.storage.endpoint=http://127.0.0.1:1",
    "management.endpoint.health.group.readiness.include=readinessState,db,storage"
})
class StorageHealthDownIT extends AbstractIntegrationTest {

  @Test
  void anUnreachableObjectStoreMakesHealthAndReadinessFail() throws Exception {
    mvc.perform(get("/actuator/health"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.status").value("DOWN"))
        .andExpect(jsonPath("$.components.storage.status").value("DOWN"));

    mvc.perform(get("/actuator/health/readiness"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.status").value("DOWN"))
        .andExpect(jsonPath("$.components.storage.status").value("DOWN"));

    mvc.perform(get("/actuator/health/liveness"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UP"));
  }
}
