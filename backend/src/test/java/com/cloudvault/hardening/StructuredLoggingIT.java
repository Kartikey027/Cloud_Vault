package com.cloudvault.hardening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.common.RequestIdFilter;
import com.cloudvault.support.AbstractIntegrationTest;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.logging.LoggingInitializationContext;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * In the production logging format every record is one JSON object and carries the correlation id
 * of the request it belongs to, so a request can be followed through a log pipeline. The
 * correlation id is the one the caller sent, which is also what the response header and the
 * problem documents carry.
 */
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = "logging.structured.format.console=logstash")
class StructuredLoggingIT extends AbstractIntegrationTest {

  /** The system property Spring Boot derives from {@code logging.structured.format.console}. */
  private static final String STRUCTURED_FORMAT_PROPERTY = "CONSOLE_LOG_STRUCTURED_FORMAT";

  @Autowired
  private LoggingSystem loggingSystem;

  @Autowired
  private ConfigurableEnvironment environment;

  /**
   * Logback is configured once per JVM, by the first application context that starts; a later
   * context keeps that configuration, so this one would otherwise log in whatever format the
   * first test class asked for. The logging system is reset and configured again from this
   * context's environment, which is what a production start-up does with the same property.
   */
  @BeforeEach
  void useTheProductionLogFormat() {
    loggingSystem.cleanUp();
    loggingSystem.initialize(new LoggingInitializationContext(environment), null, null);
  }

  /**
   * Puts the plain format back for the rest of the run: the same environment with the structured
   * format switched off, which is what the other test contexts log in. Spring Boot copies the
   * format to a system property as well, which would otherwise reach the next context.
   */
  @AfterEach
  void restoreTheDefaultLogFormat() {
    System.clearProperty(STRUCTURED_FORMAT_PROPERTY);
    MapPropertySource plain = new MapPropertySource(
        "structured-logging-test-restore", Map.of("logging.structured.format.console", ""));
    environment.getPropertySources().addFirst(plain);
    try {
      loggingSystem.cleanUp();
      loggingSystem.initialize(new LoggingInitializationContext(environment), null, null);
    } finally {
      environment.getPropertySources().remove(plain.getName());
    }
  }

  @Test
  void aRequestIsLoggedAsOneJsonObjectWithItsCorrelationId(CapturedOutput output) throws Exception {
    mvc.perform(get("/api/v1/me").header(RequestIdFilter.HEADER, "structured-log-check"))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string(RequestIdFilter.HEADER, "structured-log-check"));

    String line = output.getAll().lines()
        .filter(candidate -> candidate.contains("\"logger_name\":\"com.cloudvault.common.RequestIdFilter\""))
        .filter(candidate -> candidate.contains("structured-log-check"))
        .findFirst()
        .orElseThrow(() -> new AssertionError(
            "No request log record for the correlation id:\n" + output.getAll()));

    JsonNode record = json.readTree(line);
    assertThat(record.path("requestId").asString()).isEqualTo("structured-log-check");
    assertThat(record.path("level").asString()).isEqualTo("INFO");
    assertThat(record.path("message").asString()).startsWith("GET /api/v1/me -> 401 (");
    assertThat(record.path("@timestamp").asString()).isNotBlank();
  }
}
