package com.cloudvault.quota;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.retention.RetentionService;
import com.cloudvault.support.AbstractStorageIntegrationTest;
import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;

/**
 * The quota invariant of Phase 8: {@code used_bytes} is the size of every version of every file
 * the user still has — recycle bin included — and {@code reserved_bytes} is what live upload
 * sessions hold. Every operation is followed by a comparison of the counters with the rows.
 */
class QuotaInvariantIT extends AbstractStorageIntegrationTest {

  @Autowired
  private RetentionService retention;

  private long storedBytes(UUID userId) {
    return jdbc.queryForObject(
        "SELECT coalesce(sum(v.size_bytes), 0) FROM file_versions v"
            + " JOIN files f ON f.id = v.file_id WHERE f.owner_id = ?",
        Long.class, userId);
  }

  private long liveReservations(UUID userId) {
    return jdbc.queryForObject(
        "SELECT coalesce(sum(reservation_bytes), 0) FROM upload_sessions"
            + " WHERE user_id = ? AND state IN ('ACTIVE', 'FINALIZING')",
        Long.class, userId);
  }

  private void assertInvariant(TestUser user, String step) {
    long used = usedBytes(user.id());
    long reserved = reservedBytes(user.id());
    long quota = jdbc.queryForObject(
        "SELECT quota_bytes FROM quota_accounts WHERE user_id = ?", Long.class, user.id());
    assertThat(used).as("used bytes after %s", step).isEqualTo(storedBytes(user.id()));
    assertThat(reserved).as("reserved bytes after %s", step).isEqualTo(liveReservations(user.id()));
    assertThat(used + reserved).as("within quota after %s", step).isLessThanOrEqualTo(quota);
  }

  private UUID uploadVersion(TestUser user, UUID fileId, byte[] content) throws Exception {
    UUID sessionId = createSession(user, body("fileId", fileId, "size", content.length));
    putPart(user, sessionId, 1, content).andExpect(status().isOk());
    completeUpload(user, sessionId).andExpect(status().isOk());
    return sessionId;
  }

  private UUID versionId(TestUser user, UUID fileId, int versionNumber) throws Exception {
    String response = mvc.perform(get("/api/v1/files/" + fileId + "/versions")
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();
    List<Map<String, Object>> items = JsonPath.read(response, "$.items");
    return items.stream()
        .filter(item -> Integer.valueOf(versionNumber).equals(item.get("versionNumber")))
        .map(item -> UUID.fromString((String) item.get("id")))
        .findFirst()
        .orElseThrow(() -> new AssertionError("No version " + versionNumber));
  }

  private void restoreFile(TestUser user, UUID fileId) throws Exception {
    mvc.perform(post("/api/v1/files/" + fileId + "/restore")
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isOk());
  }

  private void restoreFolder(TestUser user, UUID folderId) throws Exception {
    mvc.perform(post("/api/v1/folders/" + folderId + "/restore")
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isOk());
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

  @Test
  void usageAlwaysEqualsTheBytesThatAreStillStored() throws Exception {
    TestUser user = registerAndLogin("invariant@example.com");
    UUID folderId = createFolder(user, "Reports", null);
    assertInvariant(user, "an empty drive");

    UUID first = uploadFile(user, "a.txt", null, randomContent(1000, 1));
    assertInvariant(user, "a new file");

    UUID second = uploadFile(user, "b.txt", folderId, randomContent(2000, 2));
    assertInvariant(user, "a second file");

    uploadVersion(user, first, randomContent(500, 3));
    assertInvariant(user, "a new version");
    assertThat(usedBytes(user.id())).isEqualTo(3500);

    // A reservation is not usage until the upload completes.
    UUID pending = createSession(user, body("fileName", "c.txt", "size", 3000));
    assertInvariant(user, "an upload in flight");
    assertThat(reservedBytes(user.id())).isEqualTo(3000);
    putPart(user, pending, 1, randomContent(3000, 4)).andExpect(status().isOk());
    completeUpload(user, pending).andExpect(status().isOk());
    assertInvariant(user, "the upload completed");
    assertThat(usedBytes(user.id())).isEqualTo(6500);

    // An aborted upload gives its reservation back and stores nothing.
    UUID aborted = createSession(user, body("fileName", "d.txt", "size", 4000));
    assertInvariant(user, "another upload in flight");
    abortUpload(user, aborted).andExpect(status().isNoContent());
    assertInvariant(user, "the upload aborted");
    assertThat(reservedBytes(user.id())).isZero();

    // An upload nobody came back to is released by the sweeper.
    UUID abandoned = createSession(user, body("fileName", "e.txt", "size", 5000));
    makeSessionStale(abandoned);
    assertThat(uploadMaintenance.expireStaleSessions()).isEqualTo(1);
    assertInvariant(user, "the abandoned upload expired");

    // Moving the pointer back to an earlier version stores nothing new.
    mvc.perform(post("/api/v1/files/" + first + "/versions/" + versionId(user, first, 1) + "/restore")
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isOk());
    assertInvariant(user, "a version restored");

    // The recycle bin keeps the bytes: deleting and restoring change nothing.
    deleteFile(user, second);
    assertInvariant(user, "a file deleted");
    assertThat(usedBytes(user.id())).isEqualTo(6500);
    restoreFile(user, second);
    assertInvariant(user, "the file restored");
    deleteFolder(user, folderId);
    assertInvariant(user, "a folder deleted");
    assertThat(usedBytes(user.id())).isEqualTo(6500);

    // A version whose file is gone fails and gives the reservation back.
    UUID orphan = createSession(user, body("fileId", first, "size", 700));
    putPart(user, orphan, 1, randomContent(700, 5)).andExpect(status().isOk());
    deleteFile(user, first);
    completeUpload(user, orphan)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("upload.target_file_missing"));
    assertInvariant(user, "a version of a deleted file failed");

    // Only the purge takes bytes away, and exactly the bytes of the versions it removed.
    // Two roots are past their window: the file in the drive root and the folder that holds the
    // other file.
    jdbc.update("UPDATE files SET deleted_at = deleted_at - interval '31 days' WHERE id = ?", first);
    jdbc.update("UPDATE folders SET deleted_at = deleted_at - interval '31 days' WHERE id = ?",
        folderId);
    assertThat(retention.purgeExpired()).isEqualTo(2);
    assertInvariant(user, "the file and the folder purged");
    assertThat(usedBytes(user.id())).isEqualTo(3000);
    assertThat(storedBytes(user.id())).isEqualTo(3000);
  }

  @Test
  void aNewVersionIsChargedLikeAnyOtherUpload() throws Exception {
    TestUser user = registerAndLogin("invariant-limit@example.com");
    setQuota(user.id(), 1500);
    UUID fileId = uploadFile(user, "notes.txt", null, randomContent(1000, 6));
    assertThat(usedBytes(user.id())).isEqualTo(1000);

    // Old versions stay stored, so they keep counting.
    startUpload(user, body("fileId", fileId, "size", 600))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("quota.exceeded"));
    assertThat(reservedBytes(user.id())).isZero();

    uploadVersion(user, fileId, randomContent(500, 7));
    assertInvariant(user, "a version that fits");
    assertThat(usedBytes(user.id())).isEqualTo(1500);

    startUpload(user, body("fileId", fileId, "size", 1))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("quota.exceeded"));
    // Freeing space means emptying the bin, not deleting: the bytes are still stored.
    deleteFile(user, fileId);
    assertInvariant(user, "the file deleted");
    startUpload(user, body("fileName", "other.txt", "size", 1))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("quota.exceeded"));

    jdbc.update("UPDATE files SET deleted_at = deleted_at - interval '31 days' WHERE id = ?", fileId);
    assertThat(retention.purgeExpired()).isEqualTo(1);
    assertInvariant(user, "the file purged");
    assertThat(usedBytes(user.id())).isZero();
  }
}
