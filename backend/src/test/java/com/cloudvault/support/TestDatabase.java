package com.cloudvault.support;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Starts the single PostgreSQL instance shared by every integration test in the JVM.
 *
 * <p>Mode is selected with the {@code cloudvault.test.db} system property or the
 * {@code CLOUDVAULT_TEST_DB} environment variable:
 *
 * <ul>
 *   <li>{@code testcontainers} – Docker is required; runs {@code postgres:18-alpine}.
 *   <li>{@code embedded} – starts PostgreSQL binaries directly; no Docker, must not run as root.
 *   <li>{@code auto} (default) – container when Docker is available, otherwise embedded.
 * </ul>
 */
public final class TestDatabase {

  private static final Logger log = LoggerFactory.getLogger(TestDatabase.class);
  private static final String POSTGRES_IMAGE =
      System.getProperty("cloudvault.test.postgres-image", "postgres:18-alpine");

  private static boolean started;
  private static String url;
  private static String username;
  private static String password;

  private TestDatabase() {}

  public static synchronized void register(DynamicPropertyRegistry registry) {
    start();
    registry.add("spring.datasource.url", () -> url);
    registry.add("spring.datasource.username", () -> username);
    registry.add("spring.datasource.password", () -> password);
  }

  private static void start() {
    if (started) {
      return;
    }
    String mode = configuredMode();
    if (useTestcontainers(mode)) {
      startContainer();
    } else {
      startEmbedded();
    }
    started = true;
    log.info("Test database ready (mode={}, url={})", mode, url);
  }

  private static String configuredMode() {
    String mode = System.getProperty("cloudvault.test.db", System.getenv("CLOUDVAULT_TEST_DB"));
    return mode == null || mode.isBlank() ? "auto" : mode.trim().toLowerCase(Locale.ROOT);
  }

  private static boolean useTestcontainers(String mode) {
    return switch (mode) {
      case "testcontainers" -> true;
      case "embedded" -> false;
      case "auto" -> dockerAvailable();
      default -> throw new IllegalArgumentException(
          "Unsupported test database mode '" + mode + "' (expected auto, testcontainers or embedded)");
    };
  }

  private static boolean dockerAvailable() {
    try {
      return DockerClientFactory.instance().isDockerAvailable();
    } catch (RuntimeException exception) {
      log.warn("Docker unavailable ({}); using embedded PostgreSQL", exception.getMessage());
      return false;
    }
  }

  private static void startContainer() {
    PostgreSQLContainer container = new PostgreSQLContainer(POSTGRES_IMAGE)
        .withDatabaseName("cloudvault")
        .withUsername("cloudvault")
        .withPassword("cloudvault")
        // Headroom for the pools of all cached test contexts.
        .withCommand("postgres", "-c", "max_connections=200");
    container.start();
    url = container.getJdbcUrl();
    username = container.getUsername();
    password = container.getPassword();
  }

  private static void startEmbedded() {
    try {
      EmbeddedPostgres postgres = EmbeddedPostgres.builder().start();
      // Credentials and database name are the defaults documented by the
      // embedded-postgres project ("postgres"/"postgres", database "postgres").
      url = "jdbc:postgresql://localhost:" + postgres.getPort() + "/postgres";
      username = "postgres";
      password = "postgres";
    } catch (IOException exception) {
      throw new IllegalStateException(
          "Could not start embedded PostgreSQL. The embedded mode must not run as root.", exception);
    }
  }
}
