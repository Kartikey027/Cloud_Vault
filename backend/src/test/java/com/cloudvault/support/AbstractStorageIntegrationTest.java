package com.cloudvault.support;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Base class for tests that need object storage in addition to the database. Adds a real
 * S3-compatible server to the application context.
 */
public abstract class AbstractStorageIntegrationTest extends AbstractIntegrationTest {

  @DynamicPropertySource
  static void registerTestStorage(DynamicPropertyRegistry registry) {
    TestStorage.register(registry);
  }
}
