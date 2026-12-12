package com.cloudvault.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import com.cloudvault.jobs.domain.JobType;
import com.cloudvault.jobs.service.JobService;
import com.cloudvault.jobs.service.JobWorker;
import com.cloudvault.storage.ObjectKeys;
import com.cloudvault.support.AbstractStorageIntegrationTest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Checksum and content-type extraction (ADR-011): the server measures what the client did not
 * declare. The object is streamed, the first bytes decide the type, and the result is written once
 * beside the immutable version row.
 */
class ChecksumExtractionIT extends AbstractStorageIntegrationTest {

  @Autowired
  private JobService jobs;

  @Autowired
  private JobWorker worker;

  @TempDir
  Path tempDir;

  // ---- Tests ---------------------------------------------------------------------------------

  @Test
  void measuresAVersionTheClientDeclaredNoChecksumFor() throws Exception {
    TestUser user = registerAndLogin("checksum@example.com");
    byte[] content = png(2048);
    UUID fileId = uploadFile(user, "picture.png", null, content);
    UUID versionId = versionIdOf(fileId);
    assertThat(jdbc.queryForObject(
        "SELECT sha256 FROM file_versions WHERE id = ?", String.class, versionId)).isNull();

    runJob(JobType.CHECKSUM_EXTRACT);

    assertThat(metadata(versionId))
        .containsEntry("sha256", sha256Hex(content))
        .containsEntry("detected_content_type", "image/png");
  }

  @Test
  void detectsTextAndBinaryAndStreamsObjectsLargerThanOneBlock() throws Exception {
    TestUser user = registerAndLogin("types@example.com");
    UUID fileId = insertFile(user.id(), null, "samples.bin");
    byte[] text = "hello, world\nsecond line\n".repeat(40).getBytes(StandardCharsets.UTF_8);
    byte[] binary = randomContent(300 * 1024, 7);
    byte[] largePng = png(300 * 1024);
    byte[] empty = new byte[0];
    UUID textVersion = insertVersion(fileId, 1, put(text), text.length, null);
    UUID binaryVersion = insertVersion(fileId, 2, put(binary), binary.length, null);
    UUID pngVersion = insertVersion(fileId, 3, put(largePng), largePng.length, null);
    UUID emptyVersion = insertVersion(fileId, 4, put(empty), 0, null);

    runJob(JobType.CHECKSUM_EXTRACT);

    assertThat(metadata(textVersion))
        .containsEntry("sha256", sha256Hex(text))
        .containsEntry("detected_content_type", "text/plain");
    assertThat(metadata(binaryVersion))
        .containsEntry("sha256", sha256Hex(binary))
        .containsEntry("detected_content_type", "application/octet-stream");
    // The signature is in the first bytes, three blocks before the end.
    assertThat(metadata(pngVersion))
        .containsEntry("sha256", sha256Hex(largePng))
        .containsEntry("detected_content_type", "image/png");
    assertThat(metadata(emptyVersion))
        .containsEntry("sha256", sha256Hex(empty))
        .containsEntry("detected_content_type", "application/octet-stream");
  }

  @Test
  void aVersionTheClientAlreadyChecksummedIsNotMeasured() throws Exception {
    TestUser user = registerAndLogin("declared@example.com");
    UUID fileId = insertFile(user.id(), null, "declared.bin");
    byte[] content = randomContent(4096, 8);
    UUID versionId = insertVersion(fileId, 1, put(content), content.length, sha256Hex(content));

    runJob(JobType.CHECKSUM_EXTRACT);

    assertThat(metadataCount(versionId)).isZero();
  }

  @Test
  void aVersionWhoseObjectIsGoneIsSkippedAndLookedAtAgainLater() throws Exception {
    TestUser user = registerAndLogin("missing@example.com");
    UUID fileId = insertFile(user.id(), null, "missing.bin");
    UUID versionId = insertVersion(fileId, 1, ObjectKeys.random(), 10, null);

    runJob(JobType.CHECKSUM_EXTRACT);

    assertThat(metadataCount(versionId)).isZero();
    // Nothing was recorded for it, so it is still pending.
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM file_versions v WHERE v.sha256 IS NULL AND NOT EXISTS "
            + "(SELECT 1 FROM file_version_metadata m WHERE m.version_id = v.id)",
        Integer.class)).isEqualTo(1);
  }

  @Test
  void runningTheJobAgainMeasuresNothingTwice() throws Exception {
    TestUser user = registerAndLogin("idempotent@example.com");
    UUID fileId = insertFile(user.id(), null, "once.bin");
    byte[] content = png(4096);
    UUID versionId = insertVersion(fileId, 1, put(content), content.length, null);
    runJob(JobType.CHECKSUM_EXTRACT);
    jdbc.update(
        "UPDATE file_version_metadata SET extracted_at = now() - interval '1 day' "
            + "WHERE version_id = ?",
        versionId);

    runJob(JobType.CHECKSUM_EXTRACT);

    assertThat(metadataCount(versionId)).isEqualTo(1);
    assertThat(jdbc.queryForObject(
        "SELECT extracted_at < now() - interval '23 hours' FROM file_version_metadata "
            + "WHERE version_id = ?",
        Boolean.class, versionId)).isTrue();
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM file_versions v WHERE v.sha256 IS NULL AND NOT EXISTS "
            + "(SELECT 1 FROM file_version_metadata m WHERE m.version_id = v.id)",
        Integer.class)).isZero();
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

  /** Random bytes behind a PNG signature. */
  private static byte[] png(int size) {
    byte[] content = randomContent(size, 11);
    byte[] signature = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
    System.arraycopy(signature, 0, content, 0, signature.length);
    return content;
  }

  private String put(byte[] content) throws IOException {
    String key = ObjectKeys.random();
    Path file = Files.createTempFile(tempDir, "object-", ".bin");
    Files.write(file, content);
    storage.put(key, file, "application/octet-stream");
    return key;
  }

  private UUID versionIdOf(UUID fileId) {
    return jdbc.queryForObject(
        "SELECT id FROM file_versions WHERE file_id = ?", UUID.class, fileId);
  }

  private UUID insertVersion(UUID fileId, int number, String objectKey, long size, String sha256) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO file_versions (id, file_id, version_number, object_key, size_bytes, sha256) "
            + "VALUES (?, ?, ?, ?, ?, ?)",
        id, fileId, number, objectKey, size, sha256);
    return id;
  }

  private Map<String, Object> metadata(UUID versionId) {
    return jdbc.queryForMap(
        "SELECT sha256, detected_content_type FROM file_version_metadata WHERE version_id = ?",
        versionId);
  }

  private int metadataCount(UUID versionId) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM file_version_metadata WHERE version_id = ?",
        Integer.class, versionId);
  }
}
