package com.cloudvault.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Share-link tokens must never reach a log file; share ids and other paths must stay readable. */
class RequestPathsTest {

  // A value that has the shape of a link token; it is not one. secret-scan: fixture
  private static final String TOKEN = "aBcDeFgHiJkLmNoPqRsTuVwXyZ0123456789-_abc";

  @Test
  void redactsTheTokenAndKeepsTheRestOfThePath() {
    String fileId = UUID.randomUUID().toString();

    assertThat(RequestPaths.redact("/api/v1/shares/" + TOKEN))
        .isEqualTo("/api/v1/shares/[redacted]");
    assertThat(RequestPaths.redact("/api/v1/shares/" + TOKEN + "/download"))
        .isEqualTo("/api/v1/shares/[redacted]/download");
    assertThat(RequestPaths.redact("/api/v1/shares/" + TOKEN + "/files/" + fileId + "/download"))
        .isEqualTo("/api/v1/shares/[redacted]/files/" + fileId + "/download")
        .doesNotContain(TOKEN);
  }

  @Test
  void leavesShareIdsAndOtherPathsAlone() {
    String shareId = UUID.randomUUID().toString();

    assertThat(RequestPaths.redact("/api/v1/shares/" + shareId))
        .isEqualTo("/api/v1/shares/" + shareId);
    assertThat(RequestPaths.redact("/api/v1/shares/received")).isEqualTo("/api/v1/shares/received");
    assertThat(RequestPaths.redact("/api/v1/files/" + shareId + "/download"))
        .isEqualTo("/api/v1/files/" + shareId + "/download");
    assertThat(RequestPaths.redact(null)).isNull();
  }
}
