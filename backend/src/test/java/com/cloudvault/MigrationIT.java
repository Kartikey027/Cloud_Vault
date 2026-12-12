package com.cloudvault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cloudvault.support.AbstractIntegrationTest;
import com.cloudvault.storage.ObjectKeys;
import java.util.List;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

/** Phase 1–3 exit gate: Flyway migrated the database and the schema expresses the invariants. */
class MigrationIT extends AbstractIntegrationTest {

  @Test
  void allMigrationsAppliedSuccessfully() {
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT version, success FROM flyway_schema_history WHERE version IS NOT NULL ORDER BY installed_rank");

    assertThat(rows).isNotEmpty();
    assertThat(rows).allSatisfy(row -> assertThat(row.get("success")).isEqualTo(Boolean.TRUE));
    assertThat(rows).extracting(row -> String.valueOf(row.get("version")))
        .containsExactly("1", "2", "3", "4", "5", "6", "7");
  }

  @Test
  void trigramExtensionIsInstalled() {
    Integer count = jdbc.queryForObject(
        "SELECT count(*) FROM pg_extension WHERE extname = 'pg_trgm'", Integer.class);

    assertThat(count).isEqualTo(1);
  }

  @Test
  void coreTablesExist() {
    List<String> tables = jdbc.queryForList(
        "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'",
        String.class);

    assertThat(tables).contains(
        "users", "quota_accounts", "auth_sessions", "audit_events", "folders", "files",
        "file_versions", "upload_sessions", "upload_parts", "shares", "background_jobs",
        "file_version_metadata", "audit_daily_rollups");
  }

  @Test
  void quotaCannotExceedItsLimit() {
    UUID userId = insertUser("quota@example.com");
    jdbc.update("INSERT INTO quota_accounts (user_id, quota_bytes) VALUES (?, ?)", userId, 1000L);

    assertThatThrownBy(() -> jdbc.update(
        "UPDATE quota_accounts SET used_bytes = 600, reserved_bytes = 500 WHERE user_id = ?", userId))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThatThrownBy(() -> jdbc.update(
        "UPDATE quota_accounts SET reserved_bytes = -1 WHERE user_id = ?", userId))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void versionNumbersAreUniquePerFile() {
    UUID ownerId = insertUser("versions@example.com");
    UUID fileId = insertFileRow(ownerId, "report.txt");
    insertVersionRow(fileId, 1, ObjectKeys.random());

    assertThatThrownBy(() -> insertVersionRow(fileId, 1, ObjectKeys.random()))
        .isInstanceOf(DataIntegrityViolationException.class);
    insertVersionRow(fileId, 2, ObjectKeys.random());
  }

  @Test
  void versionRowsCannotBeChangedOnceWritten() {
    UUID ownerId = insertUser("immutable@example.com");
    UUID fileId = insertFileRow(ownerId, "report.txt");
    UUID versionId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO file_versions (id, file_id, version_number, object_key, size_bytes) "
            + "VALUES (?, ?, 1, ?, 10)",
        versionId, fileId, ObjectKeys.random());
    // Restoring a version moves the pointer on the file; the version row itself is never rewritten.
    assertThatThrownBy(() -> jdbc.update(
        "UPDATE file_versions SET size_bytes = 20 WHERE id = ?", versionId))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThatThrownBy(() -> jdbc.update(
        "UPDATE file_versions SET object_key = ? WHERE id = ?", ObjectKeys.random(), versionId))
        .isInstanceOf(DataIntegrityViolationException.class);
    // Deleting the row is how a purge removes it, and that stays possible.
    jdbc.update("DELETE FROM file_versions WHERE id = ?", versionId);
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM file_versions WHERE id = ?", Integer.class, versionId)).isZero();
  }

  @Test
  void anUploadSessionTargetsEitherAFolderOrAFile() {
    UUID ownerId = insertUser("targets@example.com");
    UUID folderId = UUID.randomUUID();
    insertFolderRow(folderId, ownerId, null, "Docs", "docs");
    UUID fileId = insertFileRow(ownerId, "report.txt");
    // A session that names a folder and a file at once is rejected.
    assertThatThrownBy(() -> jdbc.update(
        "INSERT INTO upload_sessions (id, user_id, target_folder_id, target_file_id, intended_name, "
            + "normalized_name, total_size, chunk_size, part_count, content_type, object_key, "
            + "reservation_bytes, expires_at) "
            + "VALUES (?, ?, ?, ?, 'notes.txt', 'notes.txt', 10, 5, 2, 'text/plain', ?, 10, "
            + "now() + interval '1 hour')",
        UUID.randomUUID(), ownerId, folderId, fileId, ObjectKeys.random()))
        .isInstanceOf(DataIntegrityViolationException.class);
    // Either one alone is fine, and a session cannot point at a file that does not exist.
    insertSessionRow(ownerId, folderId, null);
    insertSessionRow(ownerId, null, fileId);
    assertThatThrownBy(() -> insertSessionRow(ownerId, null, UUID.randomUUID()))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void partsAreUniquePerSessionAndPartNumber() {
    UUID ownerId = insertUser("parts@example.com");
    UUID sessionId = insertSessionRow(ownerId);
    insertPartRow(sessionId, 1);

    assertThatThrownBy(() -> insertPartRow(sessionId, 1))
        .isInstanceOf(DataIntegrityViolationException.class);
    insertPartRow(sessionId, 2);
  }

  @Test
  void folderNameUniquenessIsEnforcedAmongLiveRowsOnly() {
    UUID ownerId = insertUser("constraints@example.com");
    UUID first = UUID.randomUUID();
    insertFolderRow(first, ownerId, null, "Docs", "docs");

    // Same owner, same parent (root), same normalised name: rejected by the partial unique index.
    assertThatThrownBy(() -> insertFolderRow(UUID.randomUUID(), ownerId, null, "DOCS", "docs"))
        .isInstanceOf(DataIntegrityViolationException.class);

    // Once the original is soft-deleted the name is free again.
    jdbc.update("UPDATE folders SET deleted_at = now() WHERE id = ?", first);
    insertFolderRow(UUID.randomUUID(), ownerId, null, "Docs", "docs");
  }

  @Test
  void folderCannotBeItsOwnParent() {
    UUID ownerId = insertUser("self-parent@example.com");
    UUID folderId = UUID.randomUUID();

    assertThatThrownBy(() -> insertFolderRow(folderId, ownerId, folderId, "Loop", "loop"))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void shareConstraintsAreEnforced() {
    UUID ownerId = insertUser("shares@example.com");
    UUID resourceId = UUID.randomUUID();
    String tokenHash = "a".repeat(64);

    insertShareRow(UUID.randomUUID(), "FILE", resourceId, ownerId, "friend@example.com", null, "VIEW", null);

    // Exactly one target: a recipient or a token hash, never both and never neither.
    assertThatThrownBy(() -> insertShareRow(
        UUID.randomUUID(), "FILE", resourceId, ownerId, "friend@example.com", tokenHash, "VIEW", null))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThatThrownBy(() -> insertShareRow(
        UUID.randomUUID(), "FILE", resourceId, ownerId, null, null, "VIEW", null))
        .isInstanceOf(DataIntegrityViolationException.class);
    // Only the two read-only permissions exist.
    assertThatThrownBy(() -> insertShareRow(
        UUID.randomUUID(), "FILE", resourceId, ownerId, "other@example.com", null, "EDIT", null))
        .isInstanceOf(DataIntegrityViolationException.class);
    // Expiry cannot precede creation.
    assertThatThrownBy(() -> jdbc.update(
        "INSERT INTO shares (id, resource_type, resource_id, creator_id, recipient_email, permission, "
            + "created_at, expires_at) VALUES (?, 'FILE', ?, ?, 'later@example.com', 'VIEW', now(), "
            + "now() - interval '1 hour')",
        UUID.randomUUID(), resourceId, ownerId))
        .isInstanceOf(DataIntegrityViolationException.class);

    // One live share per resource and recipient; a revoked one does not block a new share.
    assertThatThrownBy(() -> insertShareRow(
        UUID.randomUUID(), "FILE", resourceId, ownerId, "friend@example.com", null, "VIEW", null))
        .isInstanceOf(DataIntegrityViolationException.class);
    jdbc.update("UPDATE shares SET revoked_at = now() WHERE resource_id = ?", resourceId);
    insertShareRow(UUID.randomUUID(), "FILE", resourceId, ownerId, "friend@example.com", null, "VIEW", null);

    // A token hash is unique and must be 64 lower-case hex characters.
    insertShareRow(UUID.randomUUID(), "FILE", resourceId, ownerId, null, tokenHash, "DOWNLOAD", null);
    assertThatThrownBy(() -> insertShareRow(
        UUID.randomUUID(), "FOLDER", resourceId, ownerId, null, tokenHash, "DOWNLOAD", null))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThatThrownBy(() -> insertShareRow(
        UUID.randomUUID(), "FOLDER", resourceId, ownerId, null, "not-a-hash", "DOWNLOAD", null))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void jobConstraintsAreEnforced() {
    UUID id = UUID.randomUUID();
    insertJob(id, "TRASH_PURGE", "trash-purge");

    // The type and the state are closed sets.
    assertThatThrownBy(() -> insertJob(UUID.randomUUID(), "SEND_EMAIL", null))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThatThrownBy(() -> jdbc.update(
        "UPDATE background_jobs SET state = 'SLEEPING' WHERE id = ?", id))
        .isInstanceOf(DataIntegrityViolationException.class);
    // A running job has to carry its lease.
    assertThatThrownBy(() -> jdbc.update(
        "UPDATE background_jobs SET state = 'RUNNING' WHERE id = ?", id))
        .isInstanceOf(DataIntegrityViolationException.class);

    // One unfinished job per dedupe key; a finished one does not block the next.
    assertThatThrownBy(() -> insertJob(UUID.randomUUID(), "TRASH_PURGE", "trash-purge"))
        .isInstanceOf(DataIntegrityViolationException.class);
    jdbc.update("UPDATE background_jobs SET state = 'DONE', finished_at = now() WHERE id = ?", id);
    insertJob(UUID.randomUUID(), "TRASH_PURGE", "trash-purge");
    // Without a key there is nothing to collide with.
    insertJob(UUID.randomUUID(), "TRASH_PURGE", null);
    insertJob(UUID.randomUUID(), "TRASH_PURGE", null);
  }

  @Test
  void versionMetadataIsWrittenOnceAndGoesWithItsVersion() {
    UUID ownerId = insertUser("metadata@example.com");
    UUID fileId = insertFileRow(ownerId, "report.txt");
    UUID versionId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO file_versions (id, file_id, version_number, object_key, size_bytes) "
            + "VALUES (?, ?, 1, ?, 10)",
        versionId, fileId, ObjectKeys.random());
    jdbc.update(
        "INSERT INTO file_version_metadata (version_id, sha256, detected_content_type) "
            + "VALUES (?, ?, 'text/plain')",
        versionId, "a".repeat(64));

    assertThatThrownBy(() -> jdbc.update(
        "INSERT INTO file_version_metadata (version_id, sha256, detected_content_type) "
            + "VALUES (?, ?, 'text/plain')",
        versionId, "b".repeat(64)))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThatThrownBy(() -> jdbc.update(
        "INSERT INTO file_version_metadata (version_id, sha256, detected_content_type) "
            + "VALUES (?, ?, 'text/plain')",
        versionId, "not-a-hash"))
        .isInstanceOf(DataIntegrityViolationException.class);

    jdbc.update("DELETE FROM file_versions WHERE id = ?", versionId);
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM file_version_metadata WHERE version_id = ?",
        Integer.class, versionId))
        .isZero();
  }

  private void insertJob(UUID id, String type, String dedupeKey) {
    jdbc.update(
        "INSERT INTO background_jobs (id, type, dedupe_key, next_run_at) VALUES (?, ?, ?, now())",
        id, type, dedupeKey);
  }

  private void insertShareRow(
      UUID id, String resourceType, UUID resourceId, UUID creatorId, String recipientEmail,
      String tokenHash, String permission, Instant expiresAt) {
    jdbc.update(
        "INSERT INTO shares (id, resource_type, resource_id, creator_id, recipient_email, token_hash, "
            + "permission, created_at, expires_at) VALUES (?, ?, ?, ?, ?, ?, ?, now(), ?)",
        id, resourceType, resourceId, creatorId, recipientEmail, tokenHash, permission, expiresAt);
  }

  private UUID insertUser(String email) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO users (id, email, password_hash, status) VALUES (?, ?, ?, 'ACTIVE')",
        id, email, "$2a$12$not-a-real-hash-used-only-for-schema-tests");
    return id;
  }

  private UUID insertFileRow(UUID ownerId, String name) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO files (id, owner_id, display_name, normalized_name, state) "
            + "VALUES (?, ?, ?, ?, 'ACTIVE')",
        id, ownerId, name, name.toLowerCase(java.util.Locale.ROOT));
    return id;
  }

  private void insertVersionRow(UUID fileId, int versionNumber, String objectKey) {
    jdbc.update(
        "INSERT INTO file_versions (id, file_id, version_number, object_key, size_bytes) "
            + "VALUES (?, ?, ?, ?, ?)",
        UUID.randomUUID(), fileId, versionNumber, objectKey, 1L);
  }

  private UUID insertSessionRow(UUID userId) {
    return insertSessionRow(userId, null, null);
  }

  private UUID insertSessionRow(UUID userId, UUID targetFolderId, UUID targetFileId) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO upload_sessions (id, user_id, target_folder_id, target_file_id, intended_name, "
            + "normalized_name, total_size, chunk_size, part_count, content_type, object_key, "
            + "reservation_bytes, expires_at) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now() + interval '1 hour')",
        id, userId, targetFolderId, targetFileId, "notes.txt", "notes.txt", 10L, 5, 2,
        "text/plain", ObjectKeys.random(), 10L);
    return id;
  }

  private void insertPartRow(UUID sessionId, int partNumber) {
    jdbc.update(
        "INSERT INTO upload_parts (upload_session_id, part_number, size_bytes) VALUES (?, ?, ?)",
        sessionId, partNumber, 5L);
  }

  private void insertFolderRow(UUID id, UUID ownerId, UUID parentId, String name, String normalizedName) {
    jdbc.update(
        "INSERT INTO folders (id, owner_id, parent_id, name, normalized_name) VALUES (?, ?, ?, ?, ?)",
        id, ownerId, parentId, name, normalizedName);
  }
}
