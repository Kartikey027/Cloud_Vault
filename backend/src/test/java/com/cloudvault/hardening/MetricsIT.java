package com.cloudvault.hardening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.jobs.domain.JobType;
import com.cloudvault.jobs.service.JobService;
import com.cloudvault.jobs.service.JobWorker;
import com.cloudvault.support.AbstractStorageIntegrationTest;
import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;

/**
 * The application's own meters move with what the API does. Counters live as long as the
 * application context, which the test framework shares between test classes, so every assertion
 * compares the value before an operation with the value after it.
 */
class MetricsIT extends AbstractStorageIntegrationTest {

  @Autowired
  private JobService jobs;

  @Autowired
  private JobWorker worker;

  @Test
  void uploadsSharesAndSignInsAreCounted() throws Exception {
    register("metrics@example.com", PASSWORD);
    TestUser user = login("metrics@example.com", PASSWORD);
    String before = scrape(user);
    // A second sign-in, so the sign-in counter has something to count between the two scrapes.
    login("metrics@example.com", PASSWORD);

    UUID folderId = createFolder(user, "Reports", null);
    UUID fileId = uploadFile(user, "notes.txt", folderId, randomContent(1024, 7));
    String share = mvc.perform(post("/api/v1/shares")
            .header(HttpHeaders.AUTHORIZATION, user.bearer())
            .contentType(JSON)
            .content(jsonBody(body(
                "resourceType", "FILE",
                "resourceId", fileId,
                "permission", "VIEW"))))
        .andExpect(status().isCreated())
        .andReturn()
        .getResponse()
        .getContentAsString();
    mvc.perform(delete("/api/v1/shares/" + JsonPath.read(share, "$.share.id"))
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isNoContent());

    String after = scrape(user);
    assertThat(increase(before, after, "cloudvault_uploads_completed_total")).isEqualTo(1.0);
    assertThat(increase(before, after, "cloudvault_upload_committed_bytes_total")).isEqualTo(1024.0);
    assertThat(increase(before, after, "cloudvault_shares_creations_total")).isEqualTo(1.0);
    assertThat(increase(before, after, "cloudvault_shares_revoked_total")).isEqualTo(1.0);
    assertThat(increase(before, after, "cloudvault_auth_signins_total", "outcome=\"success\""))
        .isEqualTo(1.0);

    // Request latency is measured by Spring Boot's own instrumentation; the exact name has
    // changed between Spring Framework versions, its prefix has not.
    assertThat(after).contains("http_server_request");
  }

  @Test
  void aFailedUploadAndAFinishedJobAreCounted() throws Exception {
    TestUser user = registerAndLogin("failures@example.com");
    UUID folderId = createFolder(user, "Reports", null);
    String before = scrape(user);

    // The declared checksum is not the checksum of what was uploaded: a definitive failure.
    UUID session = createSession(user, body(
        "fileName", "broken.bin",
        "folderId", folderId,
        "size", 1024,
        "checksumSha256", "0".repeat(64)));
    putPart(user, session, 1, randomContent(1024, 9)).andExpect(status().isOk());
    completeUpload(user, session)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("upload.checksum_mismatch"));

    jobs.enqueue(JobType.AUDIT_AGGREGATE, "metrics-test", Instant.now(), 3);
    assertThat(worker.runOnce()).isEqualTo(1);

    String after = scrape(user);
    assertThat(increase(before, after, "cloudvault_uploads_failed_total",
        "code=\"upload.checksum_mismatch\"")).isEqualTo(1.0);
    assertThat(increase(before, after, "cloudvault_jobs_processed_total",
        "type=\"AUDIT_AGGREGATE\"", "outcome=\"done\"")).isEqualTo(1.0);
    // Nothing is left in the queue, and the gauge reads it from PostgreSQL.
    assertThat(sample(after, "cloudvault_jobs_unfinished")).isZero();
  }

  private String scrape(TestUser user) throws Exception {
    return mvc.perform(get("/actuator/prometheus").header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  /** How much a counter grew between two scrapes; a counter that did not exist yet started at 0. */
  private static double increase(String before, String after, String name, String... labels) {
    double start = sample(before, name, labels);
    double end = sample(after, name, labels);
    assertThat(end).as("sample of %s %s", name, Arrays.toString(labels)).isNotNaN();
    return end - (Double.isNaN(start) ? 0 : start);
  }

  /**
   * The value of the first sample of {@code name} whose labels contain all of {@code labels}, or
   * {@code NaN} when the scrape holds no such sample.
   */
  private static double sample(String body, String name, String... labels) {
    for (String line : body.split("\n")) {
      if (line.startsWith("#")) {
        continue;
      }
      int space = line.lastIndexOf(' ');
      if (space < 0) {
        continue;
      }
      String metric = line.substring(0, space);
      String metricName = metric.contains("{") ? metric.substring(0, metric.indexOf('{')) : metric;
      if (metricName.equals(name) && Arrays.stream(labels).allMatch(metric::contains)) {
        return Double.parseDouble(line.substring(space + 1).trim());
      }
    }
    return Double.NaN;
  }
}
