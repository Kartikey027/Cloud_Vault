package com.cloudvault.support;

import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/**
 * Starts the S3-compatible object store used by the storage integration tests. The image is an S3
 * emulator (see ADR-006); the application only ever sees an S3 endpoint.
 *
 * <p>One container is shared by every test class in the JVM. When Docker is unavailable the tests
 * that need storage are skipped rather than failed, so {@code mvn verify} still works on machines
 * without Docker.
 */
public final class TestStorage {

  private static final Logger log = LoggerFactory.getLogger(TestStorage.class);
  private static final String IMAGE =
      System.getProperty("cloudvault.test.s3-image", "adobe/s3mock:5.2.3");
  private static final int S3_PORT = 9090;

  private static boolean started;
  private static boolean available;
  private static String endpoint;

  private TestStorage() {}

  public static synchronized void register(DynamicPropertyRegistry registry) {
    start();
    if (!available) {
      return;
    }
    registry.add("cloudvault.storage.endpoint", () -> endpoint);
    registry.add("cloudvault.storage.access-key", () -> "foo");
    registry.add("cloudvault.storage.secret-key", () -> "bar");
    registry.add("cloudvault.storage.bucket", () -> "cloudvault-test");
  }

  public static synchronized boolean isAvailable() {
    start();
    return available;
  }

  private static void start() {
    if (started) {
      return;
    }
    started = true;
    if (!dockerAvailable()) {
      log.warn("Docker is unavailable; object-storage tests will be skipped");
      return;
    }
    try {
      GenericContainer container = new GenericContainer(DockerImageName.parse(IMAGE))
          .withExposedPorts(S3_PORT)
          .waitingFor(Wait.forHttp("/favicon.ico").forPort(S3_PORT).forStatusCode(200))
          .withStartupTimeout(Duration.ofMinutes(2));
      container.start();
      endpoint = "http://" + container.getHost() + ":" + container.getMappedPort(S3_PORT);
      available = true;
      log.info("Test object storage ready (image={}, endpoint={})", IMAGE, endpoint);
    } catch (RuntimeException exception) {
      log.warn("Could not start the object-storage container ({}); storage tests will be skipped",
          exception.getMessage());
    }
  }

  private static boolean dockerAvailable() {
    try {
      return DockerClientFactory.instance().isDockerAvailable();
    } catch (RuntimeException exception) {
      return false;
    }
  }
}
