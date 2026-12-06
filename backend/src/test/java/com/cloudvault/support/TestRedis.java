package com.cloudvault.support;

import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/**
 * Starts the Redis server used by the Redis integration tests. One container is shared by every
 * test class in the JVM. When Docker is unavailable the tests that need Redis are skipped rather
 * than failed, so {@code mvn verify} still works on machines without Docker.
 */
public final class TestRedis {

  private static final Logger log = LoggerFactory.getLogger(TestRedis.class);
  private static final String IMAGE =
      System.getProperty("cloudvault.test.redis-image", "redis:7.2.17-alpine3.22");
  private static final int REDIS_PORT = 6379;

  private static boolean started;
  private static boolean available;
  private static String host;
  private static int port;

  private TestRedis() {}

  public static synchronized void register(DynamicPropertyRegistry registry) {
    start();
    if (!available) {
      return;
    }
    registry.add("spring.data.redis.host", () -> host);
    registry.add("spring.data.redis.port", () -> port);
  }

  public static synchronized boolean isAvailable() {
    start();
    return available;
  }

  /** Removes everything the previous test left behind. */
  public static void flush(StringRedisTemplate redis) {
    redis.execute((RedisCallback<Void>) connection -> {
      connection.serverCommands().flushDb();
      return null;
    });
  }

  private static void start() {
    if (started) {
      return;
    }
    started = true;
    if (!dockerAvailable()) {
      log.warn("Docker is unavailable; Redis tests will be skipped");
      return;
    }
    try {
      GenericContainer container = new GenericContainer(DockerImageName.parse(IMAGE))
          .withExposedPorts(REDIS_PORT)
          .waitingFor(Wait.forListeningPort())
          .withStartupTimeout(Duration.ofMinutes(2));
      container.start();
      host = container.getHost();
      port = container.getMappedPort(REDIS_PORT);
      available = true;
      log.info("Test Redis ready (image={}, {}:{})", IMAGE, host, port);
    } catch (RuntimeException exception) {
      log.warn("Could not start the Redis container ({}); Redis tests will be skipped",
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
