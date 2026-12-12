package com.cloudvault.support;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.storage.StorageProvider;
import com.cloudvault.upload.service.UploadMaintenanceService;
import com.jayway.jsonpath.JsonPath;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Base class for tests that need object storage in addition to the database. Adds a real
 * S3-compatible server to the application context and the helpers used by the upload tests.
 */
public abstract class AbstractStorageIntegrationTest extends AbstractIntegrationTest {

  @Autowired
  protected StorageProvider storage;

  @Autowired
  protected UploadMaintenanceService uploadMaintenance;

  @DynamicPropertySource
  static void registerTestStorage(DynamicPropertyRegistry registry) {
    TestStorage.register(registry);
  }

  @BeforeEach
  void requireObjectStorage() {
    Assumptions.assumeTrue(
        TestStorage.isAvailable(), "Docker is unavailable; object-storage tests are skipped");
  }

  // ---- Upload helpers ------------------------------------------------------------------------

  protected ResultActions startUpload(TestUser user, Map<String, Object> body) throws Exception {
    return mvc.perform(post("/api/v1/uploads")
        .header(HttpHeaders.AUTHORIZATION, user.bearer())
        .contentType(JSON)
        .content(jsonBody(body)));
  }

  /** Starts a session that is expected to succeed and returns its id. */
  protected UUID createSession(TestUser user, Map<String, Object> body) throws Exception {
    MvcResult result = startUpload(user, body).andExpect(status().isCreated()).andReturn();
    return UUID.fromString(JsonPath.read(result.getResponse().getContentAsString(), "$.id"));
  }

  protected UUID createSession(TestUser user, String fileName, UUID folderId, long size)
      throws Exception {
    return createSession(user, body("fileName", fileName, "folderId", folderId, "size", size));
  }

  protected ResultActions putPart(TestUser user, UUID sessionId, int partNumber, byte[] content)
      throws Exception {
    return mvc.perform(put("/api/v1/uploads/" + sessionId + "/parts/" + partNumber)
        .header(HttpHeaders.AUTHORIZATION, user.bearer())
        .contentType(MediaType.APPLICATION_OCTET_STREAM)
        .content(content));
  }

  protected ResultActions putPart(
      TestUser user, UUID sessionId, int partNumber, byte[] content, String checksum)
      throws Exception {
    return mvc.perform(put("/api/v1/uploads/" + sessionId + "/parts/" + partNumber)
        .header(HttpHeaders.AUTHORIZATION, user.bearer())
        .header("X-Content-SHA256", checksum)
        .contentType(MediaType.APPLICATION_OCTET_STREAM)
        .content(content));
  }

  protected ResultActions completeUpload(TestUser user, UUID sessionId) throws Exception {
    return mvc.perform(post("/api/v1/uploads/" + sessionId + "/complete")
        .header(HttpHeaders.AUTHORIZATION, user.bearer()));
  }

  protected ResultActions completeUpload(TestUser user, UUID sessionId, Map<String, Object> body)
      throws Exception {
    return mvc.perform(post("/api/v1/uploads/" + sessionId + "/complete")
        .header(HttpHeaders.AUTHORIZATION, user.bearer())
        .contentType(JSON)
        .content(jsonBody(body)));
  }

  protected ResultActions abortUpload(TestUser user, UUID sessionId) throws Exception {
    return mvc.perform(post("/api/v1/uploads/" + sessionId + "/abort")
        .header(HttpHeaders.AUTHORIZATION, user.bearer()));
  }

  protected ResultActions getSession(TestUser user, UUID sessionId) throws Exception {
    return mvc.perform(get("/api/v1/uploads/" + sessionId)
        .header(HttpHeaders.AUTHORIZATION, user.bearer()));
  }

  /** Uploads {@code content} as a single part and completes it; returns the new file's id. */
  protected UUID uploadFile(TestUser user, String fileName, UUID folderId, byte[] content)
      throws Exception {
    UUID sessionId = createSession(
        user, body("fileName", fileName, "folderId", folderId, "size", content.length));
    putPart(user, sessionId, 1, content).andExpect(status().isOk());
    MvcResult result = completeUpload(user, sessionId).andExpect(status().isOk()).andReturn();
    return UUID.fromString(JsonPath.read(result.getResponse().getContentAsString(), "$.id"));
  }

  // ---- Data helpers --------------------------------------------------------------------------

  protected static byte[] randomContent(int size, long seed) {
    byte[] data = new byte[size];
    new Random(seed).nextBytes(data);
    return data;
  }

  protected static String sha256Hex(byte[] content) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException(exception);
    }
  }

  protected void setQuota(UUID userId, long quotaBytes) {
    jdbc.update("UPDATE quota_accounts SET quota_bytes = ? WHERE user_id = ?", quotaBytes, userId);
  }

  protected long reservedBytes(UUID userId) {
    return jdbc.queryForObject(
        "SELECT reserved_bytes FROM quota_accounts WHERE user_id = ?", Long.class, userId);
  }

  protected long usedBytes(UUID userId) {
    return jdbc.queryForObject(
        "SELECT used_bytes FROM quota_accounts WHERE user_id = ?", Long.class, userId);
  }

  protected String sessionState(UUID sessionId) {
    return jdbc.queryForObject(
        "SELECT state FROM upload_sessions WHERE id = ?", String.class, sessionId);
  }

  /** Moves a session's whole lifetime into the past so it counts as expired. */
  protected void makeSessionStale(UUID sessionId) {
    jdbc.update(
        "UPDATE upload_sessions SET created_at = created_at - interval '2 hours', "
            + "expires_at = now() - interval '1 hour' WHERE id = ?",
        sessionId);
  }

  protected String objectKeyOf(UUID fileId) {
    return jdbc.queryForObject(
        "SELECT object_key FROM file_versions WHERE file_id = ?", String.class, fileId);
  }
}
