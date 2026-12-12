package com.cloudvault.upload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.storage.StorageException;
import com.cloudvault.storage.StoredPart;
import com.cloudvault.support.AbstractStorageIntegrationTest;
import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

/**
 * A crash between object storage and the database must leave something that can be finished or
 * cleaned up, never a reservation that is held forever or usage that was never recorded.
 */
class UploadRecoveryIT extends AbstractStorageIntegrationTest {

  @Test
  void finishesAFinalizationInterruptedBeforeTheObjectWasAssembled() throws Exception {
    TestUser user = registerAndLogin("before-assembly@example.com");
    byte[] content = randomContent(2048, 1);
    UUID sessionId = createSession(user, "interrupted.bin", null, content.length);
    putPart(user, sessionId, 1, content).andExpect(status().isOk());

    // The process died right after the session moved to FINALIZING.
    jdbc.update("UPDATE upload_sessions SET state = 'FINALIZING' WHERE id = ?", sessionId);

    MvcResult completed = completeUpload(user, sessionId).andExpect(status().isOk()).andReturn();
    UUID fileId = UUID.fromString(JsonPath.read(completed.getResponse().getContentAsString(), "$.id"));
    assertThat(sessionState(sessionId)).isEqualTo("COMPLETED");
    assertThat(usedBytes(user.id())).isEqualTo(content.length);
    assertThat(reservedBytes(user.id())).isZero();
    assertThat(jdbc.queryForObject("SELECT count(*) FROM file_versions", Integer.class)).isEqualTo(1);
    assertThat(objectKeyOf(fileId)).isNotBlank();
  }

  @Test
  void finishesAFinalizationInterruptedAfterTheObjectWasAssembled() throws Exception {
    TestUser user = registerAndLogin("after-assembly@example.com");
    byte[] content = randomContent(2048, 2);
    UUID sessionId = createSession(user, "assembled.bin", null, content.length);
    putPart(user, sessionId, 1, content).andExpect(status().isOk());
    Map<String, Object> row = jdbc.queryForMap(
        "SELECT object_key, storage_upload_id FROM upload_sessions WHERE id = ?", sessionId);
    String key = (String) row.get("object_key");
    String storageUploadId = (String) row.get("storage_upload_id");

    // The process died after the store assembled the object but before the metadata commit.
    List<StoredPart> stored = storage.listParts(key, storageUploadId);
    storage.completeMultipartUpload(key, storageUploadId, stored);
    jdbc.update("UPDATE upload_sessions SET state = 'FINALIZING' WHERE id = ?", sessionId);

    MvcResult completed = completeUpload(user, sessionId).andExpect(status().isOk()).andReturn();
    UUID fileId = UUID.fromString(JsonPath.read(completed.getResponse().getContentAsString(), "$.id"));

    assertThat(objectKeyOf(fileId)).isEqualTo(key);
    assertThat(usedBytes(user.id())).isEqualTo(content.length);
    assertThat(reservedBytes(user.id())).isZero();
    assertThat(jdbc.queryForObject("SELECT count(*) FROM files", Integer.class)).isEqualTo(1);

    // Calling again is still safe.
    completeUpload(user, sessionId).andExpect(status().isOk());
    assertThat(jdbc.queryForObject("SELECT count(*) FROM files", Integer.class)).isEqualTo(1);
    assertThat(usedBytes(user.id())).isEqualTo(content.length);
  }

  @Test
  void failsASessionWhosePartsAreGoneAndWhoseObjectWasNeverAssembled() throws Exception {
    TestUser user = registerAndLogin("lost@example.com");
    UUID sessionId = createSession(user, "lost.bin", null, 2048);
    Map<String, Object> row = jdbc.queryForMap(
        "SELECT object_key, storage_upload_id FROM upload_sessions WHERE id = ?", sessionId);
    String key = (String) row.get("object_key");

    storage.abortMultipartUpload(key, (String) row.get("storage_upload_id"));
    jdbc.update("UPDATE upload_sessions SET state = 'FINALIZING' WHERE id = ?", sessionId);

    completeUpload(user, sessionId)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("upload.finalization_failed"));

    assertThat(sessionState(sessionId)).isEqualTo("FAILED");
    assertThat(reservedBytes(user.id())).isZero();
    assertThat(jdbc.queryForObject("SELECT count(*) FROM files", Integer.class)).isZero();
  }

  @Test
  void sweeperExpiresAbandonedSessionsAndDiscardsTheirParts() throws Exception {
    TestUser user = registerAndLogin("sweeper@example.com");
    setQuota(user.id(), 4L * 1024 * 1024);
    UUID first = createSession(user, "abandoned-one.bin", null, 1024);
    UUID second = createSession(user, "abandoned-two.bin", null, 2048);
    putPart(user, second, 1, randomContent(2048, 3)).andExpect(status().isOk());
    Map<String, Object> row = jdbc.queryForMap(
        "SELECT object_key, storage_upload_id FROM upload_sessions WHERE id = ?", second);
    makeSessionStale(first);
    makeSessionStale(second);
    UUID untouched = createSession(user, "fresh.bin", null, 512);

    assertThat(uploadMaintenance.expireStaleSessions()).isEqualTo(2);

    assertThat(sessionState(first)).isEqualTo("EXPIRED");
    assertThat(sessionState(second)).isEqualTo("EXPIRED");
    assertThat(sessionState(untouched)).isEqualTo("ACTIVE");
    assertThat(reservedBytes(user.id())).isEqualTo(512L);
    assertThat(usedBytes(user.id())).isZero();
    assertThatThrownBy(() -> storage.listParts(
        (String) row.get("object_key"), (String) row.get("storage_upload_id")))
        .isInstanceOf(StorageException.class);
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM audit_events WHERE action = 'UPLOAD_EXPIRED'", Integer.class))
        .isEqualTo(2);

    // Running again finds nothing left to do.
    assertThat(uploadMaintenance.expireStaleSessions()).isZero();
  }

  @Test
  void sweeperFinishesAnInterruptedFinalization() throws Exception {
    TestUser user = registerAndLogin("reconcile@example.com");
    byte[] content = randomContent(1024, 4);
    UUID sessionId = createSession(user, "reconciled.bin", null, content.length);
    putPart(user, sessionId, 1, content).andExpect(status().isOk());
    Map<String, Object> row = jdbc.queryForMap(
        "SELECT object_key, storage_upload_id FROM upload_sessions WHERE id = ?", sessionId);
    String key = (String) row.get("object_key");
    String storageUploadId = (String) row.get("storage_upload_id");
    storage.completeMultipartUpload(key, storageUploadId, storage.listParts(key, storageUploadId));
    jdbc.update("UPDATE upload_sessions SET state = 'FINALIZING' WHERE id = ?", sessionId);
    makeSessionStale(sessionId);

    assertThat(uploadMaintenance.reconcileInterruptedFinalizations()).isEqualTo(1);

    assertThat(sessionState(sessionId)).isEqualTo("COMPLETED");
    assertThat(usedBytes(user.id())).isEqualTo(content.length);
    assertThat(reservedBytes(user.id())).isZero();
    UUID fileId = jdbc.queryForObject(
        "SELECT file_id FROM upload_sessions WHERE id = ?", UUID.class, sessionId);
    assertThat(objectKeyOf(fileId)).isEqualTo(key);
  }
}
