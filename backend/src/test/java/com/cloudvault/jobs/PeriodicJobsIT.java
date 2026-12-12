package com.cloudvault.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.jobs.domain.JobType;
import com.cloudvault.jobs.service.JobService;
import com.cloudvault.jobs.service.JobWorker;
import com.cloudvault.storage.MultipartUploadInfo;
import com.cloudvault.storage.ObjectNotFoundException;
import com.cloudvault.support.AbstractStorageIntegrationTest;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;

/**
 * The periodic work of Phases 5 and 8 now runs as jobs (ADR-011): the sweep itself is unchanged,
 * but it is announced in the queue, so an interrupted run is retried and every run leaves a row
 * that says what happened.
 */
class PeriodicJobsIT extends AbstractStorageIntegrationTest {

  @Autowired
  private JobService jobs;

  @Autowired
  private JobWorker worker;

  // ---- Tests ---------------------------------------------------------------------------------

  @Test
  void uploadCleanupRunsAsAJob() throws Exception {
    TestUser user = registerAndLogin("cleanup@example.com");
    byte[] content = randomContent(2048, 21);
    UUID sessionId = createSession(user, "abandoned.bin", null, content.length);
    putPart(user, sessionId, 1, content).andExpect(status().isOk());
    String key = jdbc.queryForObject(
        "SELECT object_key FROM upload_sessions WHERE id = ?", String.class, sessionId);
    makeSessionStale(sessionId);
    assertThat(reservedBytes(user.id())).isEqualTo(content.length);

    runJob(JobType.UPLOAD_CLEANUP);

    assertThat(sessionState(sessionId)).isEqualTo("EXPIRED");
    assertThat(reservedBytes(user.id())).isZero();
    assertThat(storage.listMultipartUploads())
        .extracting(MultipartUploadInfo::key)
        .doesNotContain(key);
  }

  @Test
  void trashPurgeRunsAsAJob() throws Exception {
    TestUser user = registerAndLogin("purge@example.com");
    byte[] content = randomContent(2048, 22);
    UUID fileId = uploadFile(user, "old.txt", null, content);
    String key = objectKeyOf(fileId);
    mvc.perform(delete("/api/v1/files/" + fileId)
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isNoContent());
    jdbc.update(
        "UPDATE files SET deleted_at = deleted_at - interval '31 days' WHERE id = ?", fileId);

    runJob(JobType.TRASH_PURGE);

    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM files WHERE id = ?", Integer.class, fileId)).isZero();
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM file_versions WHERE file_id = ?", Integer.class, fileId)).isZero();
    assertThat(usedBytes(user.id())).isZero();
    assertThatThrownBy(() -> storage.stat(key)).isInstanceOf(ObjectNotFoundException.class);
  }

  @Test
  void everyDueJobIsRunOncePerPoll() throws Exception {
    registerAndLogin("poll@example.com");
    for (JobType type : JobType.values()) {
      assertThat(jobs.enqueueNow(type)).isPresent();
    }

    assertThat(worker.runOnce()).isEqualTo(JobType.values().length);

    for (JobType type : JobType.values()) {
      Map<String, Object> row = jdbc.queryForMap(
          "SELECT state, coalesce(last_error, '') AS last_error FROM background_jobs "
              + "WHERE type = ?",
          type.name());
      assertThat(row.get("state")).as("%s: %s", type, row.get("last_error")).isEqualTo("DONE");
    }
    // Nothing is left for the next poll.
    assertThat(worker.runOnce()).isZero();
  }

  // ---- Helpers -------------------------------------------------------------------------------

  private void runJob(JobType type) {
    jobs.enqueueNow(type).orElseThrow();
    worker.runOnce();
    Map<String, Object> row = jdbc.queryForMap(
        "SELECT state, coalesce(last_error, '') AS last_error FROM background_jobs WHERE type = ? "
            + "ORDER BY created_at DESC, updated_at DESC LIMIT 1",
        type.name());
    assertThat(row.get("state")).as("job outcome: %s", row.get("last_error")).isEqualTo("DONE");
  }
}
