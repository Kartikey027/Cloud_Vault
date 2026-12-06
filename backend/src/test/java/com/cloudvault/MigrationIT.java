package com.cloudvault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cloudvault.support.AbstractIntegrationTest;
import java.util.List;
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
        .containsExactly("1", "2", "3");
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
        "users", "quota_accounts", "auth_sessions", "audit_events", "folders", "files");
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

  private UUID insertUser(String email) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO users (id, email, password_hash, status) VALUES (?, ?, ?, 'ACTIVE')",
        id, email, "$2a$12$not-a-real-hash-used-only-for-schema-tests");
    return id;
  }

  private void insertFolderRow(UUID id, UUID ownerId, UUID parentId, String name, String normalizedName) {
    jdbc.update(
        "INSERT INTO folders (id, owner_id, parent_id, name, normalized_name) VALUES (?, ?, ?, ?, ?)",
        id, ownerId, parentId, name, normalizedName);
  }
}
