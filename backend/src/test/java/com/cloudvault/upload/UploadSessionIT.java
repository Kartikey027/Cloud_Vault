package com.cloudvault.upload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.storage.ObjectKeys;
import com.cloudvault.storage.ObjectNotFoundException;
import com.cloudvault.storage.StorageException;
import com.cloudvault.support.AbstractStorageIntegrationTest;
import com.jayway.jsonpath.JsonPath;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MvcResult;

/** Phase 5 exit gate: create, resume, parts, complete, abort, and the quota that follows them. */
class UploadSessionIT extends AbstractStorageIntegrationTest {

  private static final int MIB = 1024 * 1024;

  @Test
  void createsASessionAndReservesQuota() throws Exception {
    TestUser user = registerAndLogin("uploads@example.com");
    UUID folderId = createFolder(user, "Docs", null);
    byte[] content = randomContent(2048, 1);

    MvcResult result = startUpload(user, body(
            "fileName", "  Report 2026.txt ",
            "folderId", folderId,
            "size", (long) content.length,
            "checksumSha256", sha256Hex(content),
            "contentType", "text/plain"))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.state").value("ACTIVE"))
        .andExpect(jsonPath("$.fileName").value("Report 2026.txt"))
        .andExpect(jsonPath("$.folderId").value(folderId.toString()))
        .andExpect(jsonPath("$.size").value(2048))
        .andExpect(jsonPath("$.partCount").value(1))
        .andExpect(jsonPath("$.chunkSize").value(5 * MIB))
        .andExpect(jsonPath("$.contentType").value("text/plain"))
        .andExpect(jsonPath("$.parts").isEmpty())
        .andExpect(jsonPath("$.fileId").doesNotExist())
        .andReturn();
    UUID sessionId = UUID.fromString(JsonPath.read(result.getResponse().getContentAsString(), "$.id"));

    assertThat(reservedBytes(user.id())).isEqualTo(2048L);
    assertThat(usedBytes(user.id())).isZero();
    Map<String, Object> row = jdbc.queryForMap(
        "SELECT state, object_key, storage_upload_id, intended_name, normalized_name, "
            + "reservation_bytes FROM upload_sessions WHERE id = ?",
        sessionId);
    assertThat(row.get("state")).isEqualTo("ACTIVE");
    assertThat(ObjectKeys.isValid((String) row.get("object_key"))).isTrue();
    assertThat((String) row.get("storage_upload_id")).isNotBlank();
    assertThat(row.get("intended_name")).isEqualTo("Report 2026.txt");
    assertThat(row.get("normalized_name")).isEqualTo("report 2026.txt");
    assertThat(((Number) row.get("reservation_bytes")).longValue()).isEqualTo(2048L);
    // A file row appears only when the upload completes.
    assertThat(jdbc.queryForObject("SELECT count(*) FROM files", Integer.class)).isZero();
    assertThat(auditActions(user.id())).contains("UPLOAD_STARTED");
  }

  @Test
  void rejectsInvalidSessionRequestsWithoutReservingAnything() throws Exception {
    TestUser user = registerAndLogin("invalid@example.com");
    TestUser other = registerAndLogin("invalid-other@example.com");
    UUID foreignFolder = createFolder(other, "Private", null);

    startUpload(user, body("size", 10L))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("validation_error"));
    startUpload(user, body("fileName", "a.txt"))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("validation_error"));
    startUpload(user, body("fileName", "a.txt", "size", 0L))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("validation_error"));
    startUpload(user, body("fileName", "a.txt", "size", -5L))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("validation_error"));
    startUpload(user, body("fileName", "a.txt", "size", 64L * MIB + 1))
        .andExpect(status().isPayloadTooLarge())
        .andExpect(jsonPath("$.code").value("upload.file_too_large"));
    startUpload(user, body("fileName", "a.txt", "size", 10L, "chunkSize", 1024L))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("validation_error"));
    startUpload(user, body("fileName", "a.txt", "size", 10L, "chunkSize", 16L * MIB))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("validation_error"));
    startUpload(user, body("fileName", "a.txt", "size", 10L, "checksumSha256", "not-a-checksum"))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("validation_error"));
    startUpload(user, body("fileName", "a.txt", "size", 10L, "contentType", "not a media type"))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("validation_error"));
    startUpload(user, body("fileName", "a/b.txt", "size", 10L))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("validation_error"));
    startUpload(user, body("fileName", "a.txt", "size", 10L, "bogus", true))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_json"));
    startUpload(user, body("fileName", "a.txt", "size", 10L, "folderId", UUID.randomUUID()))
        .andExpect(status().isNotFound());
    // Somebody else's folder is reported exactly like one that does not exist.
    startUpload(user, body("fileName", "a.txt", "size", 10L, "folderId", foreignFolder))
        .andExpect(status().isNotFound());

    assertThat(reservedBytes(user.id())).isZero();
    assertThat(jdbc.queryForObject("SELECT count(*) FROM upload_sessions", Integer.class)).isZero();
  }

  @Test
  void rejectsSessionsThatDoNotFitTheQuota() throws Exception {
    TestUser user = registerAndLogin("quota@example.com");
    assertThat(jdbc.queryForObject(
        "SELECT quota_bytes FROM quota_accounts WHERE user_id = ?", Long.class, user.id()))
        .isEqualTo(MIB);

    startUpload(user, body("fileName", "big.bin", "size", 2L * MIB))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("quota.exceeded"));

    assertThat(reservedBytes(user.id())).isZero();
    assertThat(jdbc.queryForObject("SELECT count(*) FROM upload_sessions", Integer.class)).isZero();
  }

  @Test
  void limitsConcurrentUploadsAndIgnoresExpiredOnes() throws Exception {
    TestUser user = registerAndLogin("limits@example.com");
    UUID first = createSession(user, "one.bin", null, 1024);
    createSession(user, "two.bin", null, 1024);

    startUpload(user, body("fileName", "three.bin", "size", 1024L))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("upload.too_many_active"));
    assertThat(reservedBytes(user.id())).isEqualTo(2048L);

    // An expired session no longer holds a slot, although its reservation is only returned when
    // something expires it.
    makeSessionStale(first);
    createSession(user, "three.bin", null, 1024);
    assertThat(reservedBytes(user.id())).isEqualTo(3072L);
  }

  @Test
  void uploadsPartsIdempotentlyAndCompletesTheFile() throws Exception {
    TestUser user = registerAndLogin("parts@example.com");
    UUID folderId = createFolder(user, "Docs", null);
    byte[] firstAttempt = "first attempt ".getBytes(StandardCharsets.UTF_8);
    byte[] retry = "second attempt".getBytes(StandardCharsets.UTF_8);
    UUID sessionId = createSession(user, "notes.txt", folderId, retry.length);

    putPart(user, sessionId, 1, firstAttempt)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.partNumber").value(1))
        .andExpect(jsonPath("$.size").value(retry.length));
    // The same part number again replaces the stored part instead of adding a second one.
    putPart(user, sessionId, 1, retry, sha256Hex(retry))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.checksum").value(sha256Hex(retry)));

    getSession(user, sessionId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.state").value("ACTIVE"))
        .andExpect(jsonPath("$.parts.length()").value(1))
        .andExpect(jsonPath("$.parts[0].partNumber").value(1))
        .andExpect(jsonPath("$.parts[0].checksum").value(sha256Hex(retry)));
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM upload_parts WHERE upload_session_id = ?", Integer.class, sessionId))
        .isEqualTo(1);

    MvcResult completed = completeUpload(user, sessionId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.displayName").value("notes.txt"))
        .andExpect(jsonPath("$.folderId").value(folderId.toString()))
        .andExpect(jsonPath("$.state").value("ACTIVE"))
        .andExpect(jsonPath("$.currentVersionId").isNotEmpty())
        .andReturn();
    UUID fileId = UUID.fromString(JsonPath.read(completed.getResponse().getContentAsString(), "$.id"));

    assertThat(readObject(objectKeyOf(fileId))).isEqualTo(retry);
    Map<String, Object> version = jdbc.queryForMap(
        "SELECT version_number, size_bytes, sha256, content_type FROM file_versions WHERE file_id = ?",
        fileId);
    assertThat(((Number) version.get("version_number")).intValue()).isEqualTo(1);
    assertThat(((Number) version.get("size_bytes")).longValue()).isEqualTo(retry.length);
    assertThat(version.get("sha256")).isNull();
    assertThat(version.get("content_type")).isEqualTo("application/octet-stream");
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM upload_parts WHERE upload_session_id = ?", Integer.class, sessionId))
        .isZero();
    assertThat(sessionState(sessionId)).isEqualTo("COMPLETED");
    assertThat(jdbc.queryForObject(
        "SELECT file_id FROM upload_sessions WHERE id = ?", UUID.class, sessionId)).isEqualTo(fileId);
    // The reservation became usage, exactly once.
    assertThat(reservedBytes(user.id())).isZero();
    assertThat(usedBytes(user.id())).isEqualTo(retry.length);
    assertThat(auditActions(user.id())).contains("UPLOAD_STARTED", "FILE_UPLOADED");
  }

  @Test
  void completesAMultiPartUpload() throws Exception {
    TestUser user = registerAndLogin("multipart@example.com");
    setQuota(user.id(), 8L * MIB);
    byte[] first = randomContent(5 * MIB, 2);
    byte[] second = randomContent(1000, 3);
    UUID sessionId = createSession(user, "large.bin", null, first.length + second.length);

    putPart(user, sessionId, 1, first).andExpect(status().isOk());
    putPart(user, sessionId, 2, second).andExpect(status().isOk());

    String state = getSession(user, sessionId).andReturn().getResponse().getContentAsString();
    assertThat(JsonPath.<Integer>read(state, "$.partCount")).isEqualTo(2);
    List<Map<String, Object>> parts = JsonPath.read(state, "$.parts");
    assertThat(parts).hasSize(2);
    assertThat(JsonPath.<Integer>read(state, "$.parts[0].size")).isEqualTo(5 * MIB);
    assertThat(JsonPath.<Integer>read(state, "$.parts[1].size")).isEqualTo(1000);

    // The client may confirm the parts it believes are stored.
    List<Map<String, Object>> claimed = parts.stream()
        .map(part -> Map.of("partNumber", part.get("partNumber"), "eTag", part.get("eTag")))
        .toList();
    MvcResult completed = completeUpload(user, sessionId, body("parts", claimed))
        .andExpect(status().isOk())
        .andReturn();
    UUID fileId = UUID.fromString(JsonPath.read(completed.getResponse().getContentAsString(), "$.id"));

    byte[] expected = new byte[first.length + second.length];
    System.arraycopy(first, 0, expected, 0, first.length);
    System.arraycopy(second, 0, expected, first.length, second.length);
    assertThat(readObject(objectKeyOf(fileId))).isEqualTo(expected);
    assertThat(usedBytes(user.id())).isEqualTo(expected.length);
    assertThat(reservedBytes(user.id())).isZero();
  }

  @Test
  void completesPartsUploadedStraightToObjectStorage() throws Exception {
    TestUser user = registerAndLogin("direct@example.com");
    byte[] content = randomContent(4096, 4);
    UUID sessionId = createSession(user, "direct.bin", null, content.length);

    String url = presignPart(user, sessionId, 1);
    assertThat(url).contains("X-Amz-Signature=").contains("X-Amz-Expires=900");
    assertThat(URI.create(url).getQuery()).contains("partNumber=1").contains("uploadId=");
    assertThat(putToStorage(url, content)).isEqualTo(200);

    // The application never saw the bytes: only the store knows this part.
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM upload_parts WHERE upload_session_id = ?", Integer.class, sessionId))
        .isZero();
    getSession(user, sessionId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.parts.length()").value(1))
        .andExpect(jsonPath("$.parts[0].size").value(4096))
        .andExpect(jsonPath("$.parts[0].checksum").doesNotExist());

    MvcResult completed = completeUpload(user, sessionId).andExpect(status().isOk()).andReturn();
    UUID fileId = UUID.fromString(JsonPath.read(completed.getResponse().getContentAsString(), "$.id"));
    assertThat(readObject(objectKeyOf(fileId))).isEqualTo(content);
  }

  @Test
  void rejectsWrongSizedOrCorruptPartsWithoutStoringThem() throws Exception {
    TestUser user = registerAndLogin("badparts@example.com");
    byte[] content = randomContent(2048, 5);
    UUID sessionId = createSession(user, "strict.bin", null, content.length);

    putPart(user, sessionId, 1, randomContent(2047, 6))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("upload.invalid_part_size"));
    putPart(user, sessionId, 1, randomContent(2049, 7))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("upload.invalid_part_size"));
    putPart(user, sessionId, 1, content, sha256Hex(randomContent(2048, 8)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("upload.checksum_mismatch"));
    putPart(user, sessionId, 1, content, "not-a-checksum")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("validation_error"));

    getSession(user, sessionId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.parts").isEmpty());
    assertThat(sessionState(sessionId)).isEqualTo("ACTIVE");

    // The correct part is accepted, so a rejected attempt never poisons the session.
    putPart(user, sessionId, 1, content).andExpect(status().isOk());
    completeUpload(user, sessionId).andExpect(status().isOk());
  }

  @Test
  void rejectsPartNumbersOutsideTheSession() throws Exception {
    TestUser user = registerAndLogin("partnumbers@example.com");
    byte[] content = randomContent(512, 9);
    UUID sessionId = createSession(user, "single.bin", null, content.length);

    putPart(user, sessionId, 0, content).andExpect(status().isBadRequest());
    putPart(user, sessionId, 2, content).andExpect(status().isBadRequest());
    mvc.perform(post("/api/v1/uploads/" + sessionId + "/parts/1/presign")
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isOk());
    mvc.perform(post("/api/v1/uploads/" + sessionId + "/parts/2/presign")
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isBadRequest());
  }

  @Test
  void refusesToCompleteWithMissingOrMismatchedParts() throws Exception {
    TestUser user = registerAndLogin("incomplete@example.com");
    byte[] content = randomContent(1024, 10);
    UUID sessionId = createSession(user, "incomplete.bin", null, content.length);

    completeUpload(user, sessionId)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("upload.incomplete"));

    putPart(user, sessionId, 1, content).andExpect(status().isOk());
    completeUpload(user, sessionId, body("parts", List.of(Map.of("partNumber", 1, "eTag", "\"wrong\""))))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("upload.part_mismatch"));

    // Nothing was committed and the reservation is still held: the client can simply try again.
    assertThat(sessionState(sessionId)).isEqualTo("ACTIVE");
    assertThat(reservedBytes(user.id())).isEqualTo(content.length);
    assertThat(jdbc.queryForObject("SELECT count(*) FROM files", Integer.class)).isZero();
    completeUpload(user, sessionId).andExpect(status().isOk());
  }

  @Test
  void refusesToCompleteWhenTheStoreHoldsAPartOfTheWrongSize() throws Exception {
    TestUser user = registerAndLogin("wrongsize@example.com");
    UUID sessionId = createSession(user, "wrongsize.bin", null, 4096);

    // A client that ignores the agreed chunk size and uploads straight to the store.
    assertThat(putToStorage(presignPart(user, sessionId, 1), randomContent(100, 11))).isEqualTo(200);

    completeUpload(user, sessionId)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("upload.invalid_part_size"));
    assertThat(sessionState(sessionId)).isEqualTo("ACTIVE");
    assertThat(reservedBytes(user.id())).isEqualTo(4096L);
  }

  @Test
  void completingTwiceReturnsTheSameFile() throws Exception {
    TestUser user = registerAndLogin("duplicate@example.com");
    byte[] content = randomContent(3000, 12);
    UUID sessionId = createSession(user, "once.bin", null, content.length);
    putPart(user, sessionId, 1, content).andExpect(status().isOk());

    MvcResult first = completeUpload(user, sessionId).andExpect(status().isOk()).andReturn();
    MvcResult second = completeUpload(user, sessionId).andExpect(status().isOk()).andReturn();

    assertThat(JsonPath.<String>read(second.getResponse().getContentAsString(), "$.id"))
        .isEqualTo(JsonPath.<String>read(first.getResponse().getContentAsString(), "$.id"));
    assertThat(jdbc.queryForObject("SELECT count(*) FROM files", Integer.class)).isEqualTo(1);
    assertThat(jdbc.queryForObject("SELECT count(*) FROM file_versions", Integer.class)).isEqualTo(1);
    assertThat(usedBytes(user.id())).isEqualTo(content.length);
    assertThat(reservedBytes(user.id())).isZero();
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM audit_events WHERE action = 'FILE_UPLOADED'", Integer.class))
        .isEqualTo(1);
  }

  @Test
  void resumesAfterAnInterruption() throws Exception {
    TestUser user = registerAndLogin("resume@example.com");
    setQuota(user.id(), 8L * MIB);
    byte[] first = randomContent(5 * MIB, 13);
    byte[] second = randomContent(2048, 14);
    UUID sessionId = createSession(user, "resumed.bin", null, first.length + second.length);
    putPart(user, sessionId, 1, first).andExpect(status().isOk());

    // The browser is refreshed: all the client kept is the session id.
    String state = getSession(user, sessionId).andReturn().getResponse().getContentAsString();
    assertThat(JsonPath.<List<Map<String, Object>>>read(state, "$.parts"))
        .extracting(part -> part.get("partNumber"))
        .containsExactly(1);

    putPart(user, sessionId, 2, second).andExpect(status().isOk());
    MvcResult completed = completeUpload(user, sessionId).andExpect(status().isOk()).andReturn();
    UUID fileId = UUID.fromString(JsonPath.read(completed.getResponse().getContentAsString(), "$.id"));

    byte[] expected = new byte[first.length + second.length];
    System.arraycopy(first, 0, expected, 0, first.length);
    System.arraycopy(second, 0, expected, first.length, second.length);
    assertThat(readObject(objectKeyOf(fileId))).isEqualTo(expected);
  }

  @Test
  void abortsAndReleasesTheReservationExactlyOnce() throws Exception {
    TestUser user = registerAndLogin("abort@example.com");
    byte[] content = randomContent(1024, 15);
    UUID sessionId = createSession(user, "aborted.bin", null, content.length);
    putPart(user, sessionId, 1, content).andExpect(status().isOk());
    Map<String, Object> row = jdbc.queryForMap(
        "SELECT object_key, storage_upload_id FROM upload_sessions WHERE id = ?", sessionId);

    abortUpload(user, sessionId).andExpect(status().isNoContent());
    abortUpload(user, sessionId).andExpect(status().isNoContent());

    assertThat(sessionState(sessionId)).isEqualTo("ABORTED");
    assertThat(reservedBytes(user.id())).isZero();
    assertThat(usedBytes(user.id())).isZero();
    assertThat(auditActions(user.id())).contains("UPLOAD_ABORTED");
    assertThatThrownBy(() -> storage.listParts(
        (String) row.get("object_key"), (String) row.get("storage_upload_id")))
        .isInstanceOf(StorageException.class);

    putPart(user, sessionId, 1, content)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("upload.not_active"));
    completeUpload(user, sessionId)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("upload.not_active"));
    getSession(user, sessionId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.state").value("ABORTED"))
        .andExpect(jsonPath("$.parts").isEmpty());
  }

  @Test
  void refusesToAbortACompletedUpload() throws Exception {
    TestUser user = registerAndLogin("abort-complete@example.com");
    byte[] content = randomContent(512, 16);
    UUID sessionId = createSession(user, "done.bin", null, content.length);
    putPart(user, sessionId, 1, content).andExpect(status().isOk());
    completeUpload(user, sessionId).andExpect(status().isOk());

    abortUpload(user, sessionId)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("upload.already_completed"));
    assertThat(usedBytes(user.id())).isEqualTo(content.length);
  }

  @Test
  void verifiesTheDeclaredChecksumOfTheAssembledObject() throws Exception {
    TestUser user = registerAndLogin("checksum@example.com");
    byte[] content = randomContent(2048, 17);
    UUID sessionId = createSession(user, body(
        "fileName", "checked.bin",
        "size", (long) content.length,
        "checksumSha256", sha256Hex(randomContent(2048, 18))));
    putPart(user, sessionId, 1, content).andExpect(status().isOk());
    String key = jdbc.queryForObject(
        "SELECT object_key FROM upload_sessions WHERE id = ?", String.class, sessionId);

    completeUpload(user, sessionId)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("upload.checksum_mismatch"));

    assertThat(sessionState(sessionId)).isEqualTo("FAILED");
    assertThat(reservedBytes(user.id())).isZero();
    assertThat(jdbc.queryForObject("SELECT count(*) FROM files", Integer.class)).isZero();
    assertThatThrownBy(() -> storage.stat(key)).isInstanceOf(ObjectNotFoundException.class);
    assertThat(auditActions(user.id())).contains("UPLOAD_FAILED");

    // The same content with the right checksum succeeds and records it on the version.
    UUID good = createSession(user, body(
        "fileName", "checked.bin",
        "size", (long) content.length,
        "checksumSha256", sha256Hex(content)));
    putPart(user, good, 1, content).andExpect(status().isOk());
    MvcResult completed = completeUpload(user, good).andExpect(status().isOk()).andReturn();
    UUID fileId = UUID.fromString(JsonPath.read(completed.getResponse().getContentAsString(), "$.id"));
    assertThat(jdbc.queryForObject(
        "SELECT sha256 FROM file_versions WHERE file_id = ?", String.class, fileId))
        .isEqualTo(sha256Hex(content));
  }

  @Test
  void failsTheSessionWhenTheTargetFolderDisappears() throws Exception {
    TestUser user = registerAndLogin("foldergone@example.com");
    UUID folderId = createFolder(user, "Temporary", null);
    byte[] content = randomContent(1024, 19);
    UUID sessionId = createSession(user, "orphan.bin", folderId, content.length);
    putPart(user, sessionId, 1, content).andExpect(status().isOk());
    String key = jdbc.queryForObject(
        "SELECT object_key FROM upload_sessions WHERE id = ?", String.class, sessionId);

    mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
            .delete("/api/v1/folders/" + folderId)
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isNoContent());

    completeUpload(user, sessionId)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("upload.target_folder_missing"));

    assertThat(sessionState(sessionId)).isEqualTo("FAILED");
    assertThat(reservedBytes(user.id())).isZero();
    assertThat(usedBytes(user.id())).isZero();
    assertThat(jdbc.queryForObject("SELECT count(*) FROM files", Integer.class)).isZero();
    assertThatThrownBy(() -> storage.stat(key)).isInstanceOf(ObjectNotFoundException.class);
  }

  @Test
  void hidesOtherUsersSessions() throws Exception {
    TestUser owner = registerAndLogin("owner@example.com");
    TestUser stranger = registerAndLogin("stranger@example.com");
    byte[] content = randomContent(1024, 20);
    UUID sessionId = createSession(owner, "private.bin", null, content.length);

    getSession(stranger, sessionId).andExpect(status().isNotFound());
    putPart(stranger, sessionId, 1, content).andExpect(status().isNotFound());
    mvc.perform(post("/api/v1/uploads/" + sessionId + "/parts/1/presign")
            .header(HttpHeaders.AUTHORIZATION, stranger.bearer()))
        .andExpect(status().isNotFound());
    completeUpload(stranger, sessionId).andExpect(status().isNotFound());
    abortUpload(stranger, sessionId).andExpect(status().isNotFound());

    assertThat(sessionState(sessionId)).isEqualTo("ACTIVE");
    assertThat(reservedBytes(owner.id())).isEqualTo(content.length);
    assertThat(reservedBytes(stranger.id())).isZero();
  }

  @Test
  void requiresAuthentication() throws Exception {
    TestUser user = registerAndLogin("anonymous@example.com");
    UUID sessionId = createSession(user, "auth.bin", null, 1024);

    mvc.perform(post("/api/v1/uploads")
            .contentType(JSON).content(jsonBody(body("fileName", "a.txt", "size", 10L))))
        .andExpect(status().isUnauthorized());
    mvc.perform(get("/api/v1/uploads/" + sessionId)).andExpect(status().isUnauthorized());
    mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
            .put("/api/v1/uploads/" + sessionId + "/parts/1").content(new byte[1024]))
        .andExpect(status().isUnauthorized());
    mvc.perform(post("/api/v1/uploads/" + sessionId + "/complete")).andExpect(status().isUnauthorized());
    mvc.perform(post("/api/v1/uploads/" + sessionId + "/abort")).andExpect(status().isUnauthorized());
    assertThat(reservedBytes(user.id())).isEqualTo(1024L);
  }

  @Test
  void neverExposesStorageDetails() throws Exception {
    TestUser user = registerAndLogin("leaks@example.com");
    byte[] content = randomContent(1024, 21);
    UUID sessionId = createSession(user, "opaque.bin", null, content.length);
    putPart(user, sessionId, 1, content).andExpect(status().isOk());

    String session = getSession(user, sessionId).andReturn().getResponse().getContentAsString();
    String presigned = mvc.perform(post("/api/v1/uploads/" + sessionId + "/parts/1/presign")
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andReturn().getResponse().getContentAsString();
    String document = mvc.perform(get("/v3/api-docs")).andReturn().getResponse().getContentAsString();

    // API responses and the OpenAPI document never mention keys, buckets or credentials. A
    // presigned URL necessarily addresses its object; what it must not carry is the secret key,
    // and it must be scoped to one upload and one part.
    for (String body : List.of(session, document)) {
      assertThat(body)
          .doesNotContain("objects/")
          .doesNotContain("storageUploadId")
          .doesNotContain("secretKey")
          .doesNotContain("accessKey")
          .doesNotContain("cloudvault-test");
    }
    assertThat(presigned).doesNotContain("secretKey").contains("uploadId=").contains("partNumber=1");
  }

  @Test
  void expiredSessionsFailClosedAndReleaseTheirReservation() throws Exception {
    TestUser user = registerAndLogin("expiry@example.com");
    byte[] content = randomContent(1024, 22);
    UUID sessionId = createSession(user, "stale.bin", null, content.length);
    makeSessionStale(sessionId);

    putPart(user, sessionId, 1, content)
        .andExpect(status().isGone())
        .andExpect(jsonPath("$.code").value("upload.expired"));

    assertThat(sessionState(sessionId)).isEqualTo("EXPIRED");
    assertThat(reservedBytes(user.id())).isZero();
    assertThat(auditActions(user.id())).contains("UPLOAD_EXPIRED");
    getSession(user, sessionId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.state").value("EXPIRED"));
    completeUpload(user, sessionId)
        .andExpect(status().isGone())
        .andExpect(jsonPath("$.code").value("upload.expired"));
  }

  // ---- Helpers --------------------------------------------------------------------------------

  private List<String> auditActions(UUID actorId) {
    return jdbc.queryForList(
        "SELECT action FROM audit_events WHERE actor_id = ? ORDER BY created_at", String.class, actorId);
  }

  private byte[] readObject(String key) throws Exception {
    try (InputStream input = storage.open(key)) {
      return input.readAllBytes();
    }
  }

  private String presignPart(TestUser user, UUID sessionId, int partNumber) throws Exception {
    MvcResult result = mvc.perform(post("/api/v1/uploads/" + sessionId + "/parts/" + partNumber + "/presign")
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.partNumber").value(partNumber))
        .andReturn();
    return JsonPath.read(result.getResponse().getContentAsString(), "$.url");
  }

  private static int putToStorage(String url, byte[] content) throws Exception {
    HttpRequest request = HttpRequest.newBuilder(URI.create(url))
        .PUT(HttpRequest.BodyPublishers.ofByteArray(content))
        .build();
    return HttpClient.newHttpClient()
        .send(request, HttpResponse.BodyHandlers.ofByteArray())
        .statusCode();
  }
}
