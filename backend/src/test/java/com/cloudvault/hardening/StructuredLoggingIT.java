package com.cloudvault.hardening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.common.RequestIdFilter;
import com.cloudvault.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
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
