package com.cloudvault.upload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractStorageIntegrationTest;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** The quota invariant: used + reserved never exceeds the quota, at any point in the lifecycle. */
class UploadQuotaIT extends AbstractStorageIntegrationTest {

  private static final int MIB = 1024 * 1024;

  @Test
  void reservedPlusUsedNeverExceedsQuotaAcrossTheLifecycle() throws Exception {
    TestUser user = registerAndLogin("lifecycle@example.com");
    setQuota(user.id(), 10L * MIB);

    UUID first = createSession(user, "first.bin", null, 3L * MIB);
    assertThat(reservedBytes(user.id())).isEqualTo(3L * MIB);
    UUID second = createSession(user, "second.bin", null, 2L * MIB);
    assertThat(reservedBytes(user.id())).isEqualTo(5L * MIB);

    putPart(user, first, 1, randomContent(3 * MIB, 1)).andExpect(status().isOk());
    completeUpload(user, first).andExpect(status().isOk());
    assertThat(usedBytes(user.id())).isEqualTo(3L * MIB);
    assertThat(reservedBytes(user.id())).isEqualTo(2L * MIB);

    abortUpload(user, second).andExpect(status().isNoContent());
    assertThat(reservedBytes(user.id())).isZero();
    assertThat(usedBytes(user.id())).isEqualTo(3L * MIB);

    // One byte over the remaining space is refused...
    startUpload(user, body("fileName", "third.bin", "size", 7L * MIB + 1))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("quota.exceeded"));
    assertThat(reservedBytes(user.id())).isZero();

    // ...and exactly the remaining space is accepted, as a single 7 MiB part.
    UUID third = createSession(user, body(
        "fileName", "third.bin", "size", 7L * MIB, "chunkSize", 8L * MIB));
    assertThat(usedBytes(user.id()) + reservedBytes(user.id())).isEqualTo(10L * MIB);

    putPart(user, third, 1, randomContent(7 * MIB, 2)).andExpect(status().isOk());
    completeUpload(user, third).andExpect(status().isOk());
    assertThat(usedBytes(user.id())).isEqualTo(10L * MIB);
    assertThat(reservedBytes(user.id())).isZero();
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM quota_accounts WHERE used_bytes + reserved_bytes > quota_bytes",
        Integer.class)).isZero();
  }

  @Test
  void concurrentReservationsCannotBothTakeTheSameBytes() throws Exception {
    TestUser user = registerAndLogin("race@example.com");
    setQuota(user.id(), 5L * MIB);

    List<Integer> statuses = startTogether(
        uploadRequest(user, "left.bin", 4L * MIB),
        uploadRequest(user, "right.bin", 4L * MIB));

    assertThat(statuses).containsExactlyInAnyOrder(201, 409);
    assertThat(reservedBytes(user.id())).isEqualTo(4L * MIB);
    assertThat(jdbc.queryForObject("SELECT count(*) FROM upload_sessions", Integer.class))
        .isEqualTo(1);
  }

  @Test
  void aReservationIsReleasedExactlyOnce() throws Exception {
    TestUser user = registerAndLogin("once@example.com");
    setQuota(user.id(), 4L * MIB);

    UUID aborted = createSession(user, "aborted.bin", null, MIB);
    abortUpload(user, aborted).andExpect(status().isNoContent());
    abortUpload(user, aborted).andExpect(status().isNoContent());
    assertThat(reservedBytes(user.id())).isZero();

    UUID expired = createSession(user, "expired.bin", null, MIB);
    makeSessionStale(expired);
    getSession(user, expired).andExpect(status().isOk()).andExpect(jsonPath("$.state").value("EXPIRED"));
    abortUpload(user, expired).andExpect(status().isNoContent());
    assertThat(reservedBytes(user.id())).isZero();

    UUID swept = createSession(user, "swept.bin", null, MIB);
    makeSessionStale(swept);
    assertThat(uploadMaintenance.expireAbandonedSessions()).isEqualTo(1);
    abortUpload(user, swept).andExpect(status().isNoContent());
    assertThat(reservedBytes(user.id())).isZero();

    byte[] content = randomContent(MIB, 3);
    UUID failed = createSession(user, body(
        "fileName", "failed.bin",
        "size", (long) MIB,
        "checksumSha256", sha256Hex(randomContent(MIB, 4))));
    putPart(user, failed, 1, content).andExpect(status().isOk());
    completeUpload(user, failed)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("upload.checksum_mismatch"));
    abortUpload(user, failed).andExpect(status().isNoContent());
    completeUpload(user, failed)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("upload.not_active"));

    assertThat(reservedBytes(user.id())).isZero();
    assertThat(usedBytes(user.id())).isZero();
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM quota_accounts WHERE reserved_bytes < 0 OR used_bytes < 0",
        Integer.class)).isZero();
  }

  /**
   * Sends two requests at the same time. MockMvc executes a request when {@code perform} is called,
   * so the requests are built up front and only sent once both threads are ready.
   */
  private List<Integer> startTogether(
      MockHttpServletRequestBuilder left, MockHttpServletRequestBuilder right) throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(2);
    CountDownLatch ready = new CountDownLatch(1);
    try {
      List<Future<Integer>> futures = new ArrayList<>();
      for (MockHttpServletRequestBuilder request : List.of(left, right)) {
        futures.add(pool.submit(() -> {
          ready.await();
          return mvc.perform(request).andReturn().getResponse().getStatus();
        }));
      }
      ready.countDown();
      List<Integer> statuses = new ArrayList<>();
      for (Future<Integer> future : futures) {
        statuses.add(future.get());
      }
      return statuses;
    } finally {
      pool.shutdownNow();
    }
  }

  private MockHttpServletRequestBuilder uploadRequest(TestUser user, String fileName, long size) {
    return post("/api/v1/uploads")
        .header(HttpHeaders.AUTHORIZATION, user.bearer())
        .contentType(JSON)
        .content(jsonBody(body("fileName", fileName, "size", size)));
  }
}
