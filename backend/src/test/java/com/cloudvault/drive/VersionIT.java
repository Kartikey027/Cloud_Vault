package com.cloudvault.drive;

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
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Version history (Phase 8): a second upload to the same file becomes its next version, an earlier
 * version can be made current again, and nothing ever rewrites a version row.
 */
class VersionIT extends AbstractStorageIntegrationTest {

  // ---- Helpers -------------------------------------------------------------------------------

  /** Uploads {@code content} as the next version of {@code fileId} and returns the session id. */
  private UUID uploadVersion(TestUser user, UUID fileId, byte[] content) throws Exception {
    UUID sessionId = createSession(user, body("fileId", fileId, "size", content.length));
    putPart(user, sessionId, 1, content).andExpect(status().isOk());
    completeUpload(user, sessionId).andExpect(status().isOk());
    return sessionId;
  }

  private ResultActions listVersions(TestUser user, UUID fileId) throws Exception {
    return mvc.perform(get("/api/v1/files/" + fileId + "/versions")
        .header(HttpHeaders.AUTHORIZATION, user.bearer()));
  }

  private ResultActions restoreVersion(TestUser user, UUID fileId, UUID versionId)
      throws Exception {
    return mvc.perform(post("/api/v1/files/" + fileId + "/versions/" + versionId + "/restore")
        .header(HttpHeaders.AUTHORIZATION, user.bearer()));
  }

  private UUID versionId(TestUser user, UUID fileId, int versionNumber) throws Exception {
    String response = listVersions(user, fileId).andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();
    List<Map<String, Object>> items = JsonPath.read(response, "$.items");
    return items.stream()
        .filter(item -> Integer.valueOf(versionNumber).equals(item.get("versionNumber")))
        .map(item -> UUID.fromString((String) item.get("id")))
        .findFirst()
        .orElseThrow(() -> new AssertionError("No version " + versionNumber));
  }

  private String objectKeyOfVersion(UUID fileId, int versionNumber) {
    return jdbc.queryForObject(
        "SELECT object_key FROM file_versions WHERE file_id = ? AND version_number = ?",
        String.class, fileId, versionNumber);
  }

  private byte[] storedBytes(String objectKey) throws IOException {
    try (InputStream input = storage.open(objectKey)) {
      return input.readAllBytes();
    }
  }

  private UUID currentVersionId(UUID fileId) {
    return jdbc.queryForObject(
        "SELECT current_version_id FROM files WHERE id = ?", UUID.class, fileId);
  }

  private int auditCount(String action, UUID resourceId) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM audit_events WHERE action = ? AND resource_id = ?",
        Integer.class, action, resourceId);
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

  // ---- Uploading a version -------------------------------------------------------------------

  @Test
  void aSecondUploadToTheSameFileBecomesVersionTwoAndMovesThePointer() throws Exception {
    TestUser user = registerAndLogin("versions@example.com");
    UUID folderId = createFolder(user, "Reports", null);
    byte[] first = randomContent(1024, 1);
    byte[] second = randomContent(2048, 2);
    UUID fileId = uploadFile(user, "notes.txt", folderId, first);

    // The session names the file, not a folder, and needs no file name.
    UUID sessionId = createSession(user, body("fileId", fileId, "size", second.length));
    getSession(user, sessionId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.targetFileId").value(fileId.toString()))
        .andExpect(jsonPath("$.fileName").value("notes.txt"));
    putPart(user, sessionId, 1, second).andExpect(status().isOk());
    completeUpload(user, sessionId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(fileId.toString()))
        .andExpect(jsonPath("$.displayName").value("notes.txt"))
        .andExpect(jsonPath("$.folderId").value(folderId.toString()));

    // Two versions, newest first, and the second one is what the file points at.
    listVersions(user, fileId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(2))
        .andExpect(jsonPath("$.items[0].versionNumber").value(2))
        .andExpect(jsonPath("$.items[0].sizeBytes").value(2048))
        .andExpect(jsonPath("$.items[0].current").value(true))
        .andExpect(jsonPath("$.items[1].versionNumber").value(1))
        .andExpect(jsonPath("$.items[1].sizeBytes").value(1024))
        .andExpect(jsonPath("$.items[1].current").value(false))
        .andExpect(jsonPath("$.nextCursor").isEmpty());
    UUID secondVersionId = versionId(user, fileId, 2);
    assertThat(currentVersionId(fileId)).isEqualTo(secondVersionId);

    // Both objects are still stored: the old version is not replaced, it is kept.
    assertThat(storedBytes(objectKeyOfVersion(fileId, 1))).isEqualTo(first);
    assertThat(storedBytes(objectKeyOfVersion(fileId, 2))).isEqualTo(second);
    assertThat(objectKeyOfVersion(fileId, 1)).isNotEqualTo(objectKeyOfVersion(fileId, 2));
    assertThat(usedBytes(user.id())).isEqualTo(first.length + second.length);
    assertThat(auditCount("FILE_VERSION_UPLOADED", fileId)).isEqualTo(1);
    assertThat(auditCount("FILE_UPLOADED", fileId)).isEqualTo(1);
  }

  @Test
  void aVersionUploadMustNotNameAFolderOrAFileTheCallerCannotSee() throws Exception {
    TestUser owner = registerAndLogin("version-owner@example.com");
    TestUser stranger = registerAndLogin("version-stranger@example.com");
    UUID folderId = createFolder(owner, "Reports", null);
    UUID fileId = uploadFile(owner, "notes.txt", null, randomContent(512, 3));

    startUpload(owner, body("fileId", fileId, "folderId", folderId, "size", 512))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("validation_error"))
        .andExpect(jsonPath("$.errors[0].field").value("folderId"));
    startUpload(stranger, body("fileId", fileId, "size", 512))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("not_found"));
    startUpload(owner, body("fileId", UUID.randomUUID(), "size", 512))
        .andExpect(status().isNotFound());
    // Nothing was reserved by the rejected attempts.
    assertThat(reservedBytes(owner.id())).isZero();
    assertThat(reservedBytes(stranger.id())).isZero();

    // A new file still needs its name.
    startUpload(owner, body("size", 512))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("validation_error"))
        .andExpect(jsonPath("$.errors[0].field").value("fileName"));
    startUpload(owner, body("fileName", "   ", "size", 512))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value("fileName"));
  }

  @Test
  void completingAVersionUploadAfterTheFileWasDeletedFailsAndReleasesTheReservation()
      throws Exception {
    TestUser user = registerAndLogin("version-deleted@example.com");
    byte[] content = randomContent(4096, 4);
    UUID fileId = uploadFile(user, "notes.txt", null, randomContent(512, 5));

    UUID sessionId = createSession(user, body("fileId", fileId, "size", content.length));
    assertThat(reservedBytes(user.id())).isEqualTo(content.length);
    putPart(user, sessionId, 1, content).andExpect(status().isOk());
    String objectKey = jdbc.queryForObject(
        "SELECT object_key FROM upload_sessions WHERE id = ?", String.class, sessionId);

    mvc.perform(delete("/api/v1/files/" + fileId)
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isNoContent());

    completeUpload(user, sessionId)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("upload.target_file_missing"));
    assertThat(reservedBytes(user.id())).isZero();
    assertThat(usedBytes(user.id())).isEqualTo(512);
    assertThat(sessionState(sessionId)).isEqualTo("FAILED");
    // The assembled object is not left behind.
    assertThatThrownBy(() -> storage.stat(objectKey))
        .isInstanceOf(ObjectNotFoundException.class);
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM file_versions WHERE file_id = ?", Integer.class, fileId)).isEqualTo(1);
  }

  // ---- Restoring a version -------------------------------------------------------------------

  @Test
  void restoringAnEarlierVersionMakesItCurrentWithoutChangingHistory() throws Exception {
    TestUser user = registerAndLogin("restore@example.com");
    byte[] first = randomContent(1024, 6);
    byte[] second = randomContent(2048, 7);
    UUID fileId = uploadFile(user, "notes.txt", null, first);
    uploadVersion(user, fileId, second);
    UUID firstVersionId = versionId(user, fileId, 1);
    UUID secondVersionId = versionId(user, fileId, 2);

    restoreVersion(user, fileId, firstVersionId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(fileId.toString()))
        .andExpect(jsonPath("$.currentVersionId").value(firstVersionId.toString()));

    // The pointer moved; the history is the same two uploads, now with the first one current.
    assertThat(currentVersionId(fileId)).isEqualTo(firstVersionId);
    listVersions(user, fileId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(2))
        .andExpect(jsonPath("$.items[0].versionNumber").value(2))
        .andExpect(jsonPath("$.items[0].current").value(false))
        .andExpect(jsonPath("$.items[1].versionNumber").value(1))
        .andExpect(jsonPath("$.items[1].current").value(true));

    // A download returns the restored content and names the restored version.
    String download = getJson(user, "/api/v1/files/" + fileId + "/download");
    assertThat((String) JsonPath.read(download, "$.versionId"))
        .isEqualTo(firstVersionId.toString());
    assertThat(JsonPath.<Integer>read(download, "$.size")).isEqualTo(1024);
    assertThat(storedBytes(objectKeyOfVersion(fileId, 1))).isEqualTo(first);
    assertThat(storedBytes(objectKeyOfVersion(fileId, 2))).isEqualTo(second);
    // Moving the pointer costs nothing and copies nothing.
    assertThat(usedBytes(user.id())).isEqualTo(first.length + second.length);
    assertThat(auditCount("FILE_VERSION_RESTORED", fileId)).isEqualTo(1);

    // Restoring the version that is already current changes nothing and records nothing.
    restoreVersion(user, fileId, firstVersionId).andExpect(status().isOk());
    assertThat(auditCount("FILE_VERSION_RESTORED", fileId)).isEqualTo(1);
    // The other version can be made current again.
    restoreVersion(user, fileId, secondVersionId).andExpect(status().isOk());
    assertThat(currentVersionId(fileId)).isEqualTo(secondVersionId);
    assertThat(auditCount("FILE_VERSION_RESTORED", fileId)).isEqualTo(2);
  }

  @Test
  void aVersionCannotBeRewrittenNotEvenByTheDatabase() throws Exception {
    TestUser user = registerAndLogin("immutable@example.com");
    UUID fileId = insertFile(user.id(), null, "seeded.txt");
    UUID versionId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO file_versions (id, file_id, version_number, object_key, size_bytes) "
            + "VALUES (?, ?, 1, ?, 10)",
        versionId, fileId, "objects/" + UUID.randomUUID());

    assertThatThrownBy(() -> jdbc.update(
        "UPDATE file_versions SET size_bytes = 11 WHERE id = ?", versionId))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThatThrownBy(() -> jdbc.update(
        "UPDATE file_versions SET version_number = 2 WHERE id = ?", versionId))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  // ---- Reading the history -------------------------------------------------------------------

  @Test
  void theHistoryIsPaginatedNewestFirstAndCursorsStayWithTheirFile() throws Exception {
    TestUser user = registerAndLogin("history@example.com");
    UUID fileId = uploadFile(user, "notes.txt", null, randomContent(512, 8));
    uploadVersion(user, fileId, randomContent(512, 9));
    uploadVersion(user, fileId, randomContent(512, 10));
    UUID otherFileId = uploadFile(user, "other.txt", null, randomContent(512, 11));
    uploadVersion(user, otherFileId, randomContent(512, 12));

    String firstPage = mvc.perform(get("/api/v1/files/" + fileId + "/versions")
            .param("limit", "2")
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(2))
        .andExpect(jsonPath("$.items[0].versionNumber").value(3))
        .andExpect(jsonPath("$.items[1].versionNumber").value(2))
        .andReturn().getResponse().getContentAsString();
    String cursor = JsonPath.read(firstPage, "$.nextCursor");
    assertThat(cursor).isNotBlank();

    mvc.perform(get("/api/v1/files/" + fileId + "/versions")
            .param("limit", "2")
            .param("cursor", cursor)
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(1))
        .andExpect(jsonPath("$.items[0].versionNumber").value(1))
        .andExpect(jsonPath("$.nextCursor").isEmpty());

    // A cursor issued for one file or for another listing is rejected, not misread.
    mvc.perform(get("/api/v1/files/" + otherFileId + "/versions")
            .param("cursor", cursor)
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("invalid_cursor"));
    mvc.perform(get("/api/v1/files/" + fileId + "/versions")
            .param("cursor", "not-a-cursor")
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("invalid_cursor"));
    mvc.perform(get("/api/v1/files/" + fileId + "/versions")
            .param("limit", "0")
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("validation_error"));
  }

  @Test
  void aRecipientMayReadTheHistoryButOnlyTheOwnerMayRestore() throws Exception {
    TestUser owner = registerAndLogin("history-owner@example.com");
    TestUser recipient = registerAndLogin("history-recipient@example.com");
    TestUser stranger = registerAndLogin("history-stranger@example.com");
    UUID fileId = uploadFile(owner, "notes.txt", null, randomContent(512, 13));
    uploadVersion(owner, fileId, randomContent(512, 14));
    UUID firstVersionId = versionId(owner, fileId, 1);
    shareWith(owner, "FILE", fileId, recipient.email());

    listVersions(recipient, fileId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(2));
    listVersions(stranger, fileId).andExpect(status().isNotFound());
    listVersions(owner, UUID.randomUUID()).andExpect(status().isNotFound());

    // Restore is a mutation and stays owner-only; to anybody else the version does not exist.
    restoreVersion(recipient, fileId, firstVersionId).andExpect(status().isNotFound());
    restoreVersion(stranger, fileId, firstVersionId).andExpect(status().isNotFound());
    // A version id of another file is not a version of this one.
    UUID otherFileId = uploadFile(owner, "other.txt", null, randomContent(512, 15));
    UUID otherVersionId = versionId(owner, otherFileId, 1);
    restoreVersion(owner, fileId, otherVersionId).andExpect(status().isNotFound());
    restoreVersion(owner, fileId, UUID.randomUUID()).andExpect(status().isNotFound());

    // The share ends with its revocation and while the file is in the recycle bin.
    jdbc.update("UPDATE shares SET revoked_at = now() WHERE resource_id = ?", fileId);
    listVersions(recipient, fileId).andExpect(status().isNotFound());
  }
}
