package com.cloudvault.retention;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.storage.ObjectNotFoundException;
import com.cloudvault.support.AbstractStorageIntegrationTest;
import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;

/**
 * The purge sweep (Phase 8): once the retention window has ended, an item leaves the recycle bin
 * for good — rows, objects, shares and quota — while anything restored or still inside the window
 * is left alone.
 */
class RetentionIT extends AbstractStorageIntegrationTest {

  @Autowired
  private RetentionService retention;

  // ---- Helpers -------------------------------------------------------------------------------

  /** Moves a soft-deleted item's deletion 31 days into the past, past the 30-day window. */
  private void agePastRetention(UUID id) {
    jdbc.update("UPDATE folders SET deleted_at = deleted_at - interval '31 days' WHERE id = ?", id);
    jdbc.update("UPDATE files SET deleted_at = deleted_at - interval '31 days' WHERE id = ?", id);
  }

  private void deleteFile(TestUser user, UUID fileId) throws Exception {
    mvc.perform(delete("/api/v1/files/" + fileId)
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isNoContent());
  }

  private void deleteFolder(TestUser user, UUID folderId) throws Exception {
    mvc.perform(delete("/api/v1/folders/" + folderId)
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isNoContent());
  }

  private void shareWith(TestUser owner, String type, UUID resourceId, String recipient)
      throws Exception {
    mvc.perform(post("/api/v1/shares")
            .header(HttpHeaders.AUTHORIZATION, owner.bearer())
            .contentType(JSON)
            .content(jsonBody(body(
                "resourceType", type,
                "resourceId", resourceId,
                "recipientEmail", recipient,
                "permission", "DOWNLOAD"))))
        .andExpect(status().isCreated());
  }

  private int count(String sql, Object... parameters) {
    return jdbc.queryForObject(sql, Integer.class, parameters);
  }

  private List<String> objectKeysOf(UUID fileId) {
    return jdbc.queryForList(
        "SELECT object_key FROM file_versions WHERE file_id = ?", String.class, fileId);
  }

  private List<String> trashNames(TestUser user) throws Exception {
    String response = mvc.perform(get("/api/v1/trash")
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();
    return JsonPath.read(response, "$.items[*].name");
  }

  // ---- Tests ---------------------------------------------------------------------------------

  @Test
  void nothingIsPurgedWhileTheItemIsInsideTheWindow() throws Exception {
    TestUser user = registerAndLogin("retention-window@example.com");
    UUID fileId = uploadFile(user, "notes.txt", null, randomContent(1024, 1));
    deleteFile(user, fileId);

    assertThat(retention.purgeExpired()).isZero();
    assertThat(trashNames(user)).containsExactly("notes.txt");
    assertThat(count("SELECT count(*) FROM files WHERE id = ?", fileId)).isEqualTo(1);
    assertThat(usedBytes(user.id())).isEqualTo(1024);

    // A live item is never a candidate, whatever its timestamps say.
    assertThat(retention.purgeExpired()).isZero();
  }

  @Test
  void purgingAFileRemovesItsRowsObjectsSharesAndQuota() throws Exception {
    TestUser owner = registerAndLogin("retention-owner@example.com");
    TestUser recipient = registerAndLogin("retention-recipient@example.com");
    byte[] first = randomContent(1024, 2);
    byte[] second = randomContent(2048, 3);
    UUID fileId = uploadFile(owner, "notes.txt", null, first);
    UUID sessionId = createSession(owner, body("fileId", fileId, "size", second.length));
    putPart(owner, sessionId, 1, second).andExpect(status().isOk());
    completeUpload(owner, sessionId).andExpect(status().isOk());
    List<String> objectKeys = objectKeysOf(fileId);
    assertThat(objectKeys).hasSize(2);
    shareWith(owner, "FILE", fileId, recipient.email());
    assertThat(usedBytes(owner.id())).isEqualTo(first.length + second.length);

    deleteFile(owner, fileId);
    agePastRetention(fileId);
    assertThat(retention.purgeExpired()).isEqualTo(1);

    assertThat(count("SELECT count(*) FROM files WHERE id = ?", fileId)).isZero();
    assertThat(count("SELECT count(*) FROM file_versions WHERE file_id = ?", fileId)).isZero();
    assertThat(count("SELECT count(*) FROM shares WHERE resource_id = ?", fileId)).isZero();
    // The session that created the version is gone with the file it created.
    assertThat(count("SELECT count(*) FROM upload_sessions WHERE id = ?", sessionId)).isZero();
    for (String objectKey : objectKeys) {
      assertThatThrownBy(() -> storage.stat(objectKey))
          .as("object %s must be gone", objectKey)
          .isInstanceOf(ObjectNotFoundException.class);
    }
    assertThat(usedBytes(owner.id())).isZero();
    assertThat(reservedBytes(owner.id())).isZero();
    assertThat(trashNames(owner)).isEmpty();
    assertThat(count(
        "SELECT count(*) FROM audit_events WHERE action = 'FILE_PURGED' AND resource_id = ?",
        fileId)).isEqualTo(1);
    mvc.perform(get("/api/v1/files/" + fileId + "/download")
            .header(HttpHeaders.AUTHORIZATION, recipient.bearer()))
        .andExpect(status().isNotFound());

    // Running the sweep again finds nothing left to do.
    assertThat(retention.purgeExpired()).isZero();
  }

  @Test
  void purgingAFolderTakesItsSubtreeUploadsAndSharesWithIt() throws Exception {
    TestUser owner = registerAndLogin("retention-folder@example.com");
    TestUser recipient = registerAndLogin("retention-folder-recipient@example.com");
    UUID outer = createFolder(owner, "Outer", null);
    UUID inner = createFolder(owner, "Inner", outer);
    UUID outerFile = uploadFile(owner, "outer.txt", outer, randomContent(512, 4));
    UUID innerFile = uploadFile(owner, "inner.txt", inner, randomContent(768, 5));
    shareWith(owner, "FOLDER", outer, recipient.email());
    shareWith(owner, "FILE", innerFile, recipient.email());
    List<String> objectKeys = objectKeysOf(outerFile);
    objectKeys.addAll(objectKeysOf(innerFile));
    long stored = usedBytes(owner.id());
    assertThat(stored).isEqualTo(512 + 768);

    // Two uploads are still in flight: one into the folder, one as a new version of a file in it.
    UUID intoFolder = createSession(owner, body("fileName", "later.txt", "folderId", outer,
        "size", 4096));
    UUID intoFile = createSession(owner, body("fileId", innerFile, "size", 2048));
    assertThat(reservedBytes(owner.id())).isEqualTo(4096 + 2048);

    deleteFolder(owner, outer);
    agePastRetention(outer);
    assertThat(retention.purgeExpired()).isEqualTo(1);

    assertThat(count("SELECT count(*) FROM folders WHERE id IN (?, ?)", outer, inner)).isZero();
    assertThat(count("SELECT count(*) FROM files WHERE id IN (?, ?)", outerFile, innerFile))
        .isZero();
    assertThat(count("SELECT count(*) FROM file_versions")).isZero();
    assertThat(count("SELECT count(*) FROM shares")).isZero();
    for (String objectKey : objectKeys) {
      assertThatThrownBy(() -> storage.stat(objectKey))
          .as("object %s must be gone", objectKey)
          .isInstanceOf(ObjectNotFoundException.class);
    }

    // The sessions that were still live are expired, released and no longer point at anything;
    // the sessions that had created the files are deleted with them.
    assertThat(sessionState(intoFolder)).isEqualTo("EXPIRED");
    assertThat(sessionState(intoFile)).isEqualTo("EXPIRED");
    assertThat(jdbc.queryForObject(
        "SELECT target_folder_id IS NULL AND target_file_id IS NULL FROM upload_sessions"
            + " WHERE id = ?", Boolean.class, intoFolder)).isTrue();
    assertThat(jdbc.queryForObject(
        "SELECT target_folder_id IS NULL AND target_file_id IS NULL FROM upload_sessions"
            + " WHERE id = ?", Boolean.class, intoFile)).isTrue();
    assertThat(count("SELECT count(*) FROM upload_sessions WHERE file_id IS NOT NULL")).isZero();
    assertThat(reservedBytes(owner.id())).isZero();
    assertThat(usedBytes(owner.id())).isZero();
    assertThat(count(
        "SELECT count(*) FROM audit_events WHERE action = 'UPLOAD_EXPIRED'"
            + " AND metadata ->> 'reason' = 'target_purged'")).isEqualTo(2);
    assertThat(count(
        "SELECT count(*) FROM audit_events WHERE action = 'FOLDER_PURGED' AND resource_id = ?",
        outer)).isEqualTo(1);
    // A client that comes back to a session whose target was purged is told it has expired.
    completeUpload(owner, intoFolder)
        .andExpect(status().isGone())
        .andExpect(jsonPath("$.code").value("upload.expired"));
    assertThat(reservedBytes(owner.id())).isZero();
  }

  @Test
  void aRestoreThatCommittedFirstWinsOverTheSweep() throws Exception {
    TestUser user = registerAndLogin("retention-restore@example.com");
    UUID fileId = uploadFile(user, "notes.txt", null, randomContent(1024, 6));
    deleteFile(user, fileId);
    agePastRetention(fileId);

    mvc.perform(post("/api/v1/files/" + fileId + "/restore")
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isOk());

    assertThat(retention.purgeExpired()).isZero();
    assertThat(count("SELECT count(*) FROM files WHERE id = ? AND deleted_at IS NULL", fileId))
        .isEqualTo(1);
    assertThat(usedBytes(user.id())).isEqualTo(1024);
    assertThat(trashNames(user)).isEmpty();
  }

  @Test
  void theSweepPurgesOnlyWhatIsPastItsWindow() throws Exception {
    TestUser aged = registerAndLogin("retention-aged@example.com");
    TestUser fresh = registerAndLogin("retention-fresh@example.com");
    UUID agedFile = uploadFile(aged, "old.txt", null, randomContent(512, 7));
    UUID freshFile = uploadFile(fresh, "new.txt", null, randomContent(512, 8));
    deleteFile(aged, agedFile);
    deleteFile(fresh, freshFile);
    agePastRetention(agedFile);

    assertThat(retention.purgeExpired()).isEqualTo(1);
    assertThat(trashNames(aged)).isEmpty();
    assertThat(trashNames(fresh)).containsExactly("new.txt");
    assertThat(usedBytes(aged.id())).isZero();
    assertThat(usedBytes(fresh.id())).isEqualTo(512);
  }

  @Test
  void anItemWhosePurgeFailsIsSkippedAndTriedAgain() throws Exception {
    TestUser user = registerAndLogin("retention-retry@example.com");
    UUID fileId = uploadFile(user, "notes.txt", null, randomContent(1024, 9));
    deleteFile(user, fileId);
    agePastRetention(fileId);
    // An account that does not hold the bytes cannot give them back: the purge must not
    // half-apply, and the item has to stay in the bin for the next run.
    jdbc.update("UPDATE quota_accounts SET used_bytes = 0 WHERE user_id = ?", user.id());

    assertThat(retention.purgeExpired()).isZero();
    assertThat(count("SELECT count(*) FROM files WHERE id = ?", fileId)).isEqualTo(1);
    assertThat(count("SELECT count(*) FROM file_versions WHERE file_id = ?", fileId)).isEqualTo(1);
    assertThat(count(
        "SELECT count(*) FROM audit_events WHERE action = 'FILE_PURGED' AND resource_id = ?",
        fileId)).isZero();
    assertThat(trashNames(user)).containsExactly("notes.txt");

    jdbc.update("UPDATE quota_accounts SET used_bytes = 1024 WHERE user_id = ?", user.id());
    assertThat(retention.purgeExpired()).isEqualTo(1);
    assertThat(count("SELECT count(*) FROM files WHERE id = ?", fileId)).isZero();
    assertThat(usedBytes(user.id())).isZero();
  }
}
