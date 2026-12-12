package com.cloudvault.drive.repository;

import com.cloudvault.common.PageCursor;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * The SQL of the recycle bin (Phase 8): what was deleted, what can be brought back and what the
 * purge sweep removes. Soft-deleted rows are invisible to the JPA repositories, so the statements
 * here work on them directly.
 *
 * <p>An item is a <em>root</em> of the bin when the folder containing it is not itself
 * soft-deleted: a deleted folder is one entry, and its whole subtree goes with it when it is
 * restored or purged. Ownership is part of every statement that reads or writes one row.
 */
@Repository
public class TrashQueryRepository {

  /** One soft-deleted item. */
  public record TrashRow(
      boolean folder, UUID id, String name, UUID containerId, Instant deletedAt) {}

  /** A folder of a subtree; {@code depth} is 0 for the root of the subtree. */
  public record SubtreeFolder(
      UUID id, UUID parentId, String name, String normalizedName, int depth) {}

  /** An item whose retention window may have ended. The sweep re-checks it under the owner lock. */
  public record PurgeCandidate(boolean folder, UUID id, UUID ownerId) {}

  /** One stored object of a version that is about to be removed. */
  public record StoredObject(String objectKey, long sizeBytes) {}

  /** An upload session that points at an item that is about to be removed. */
  public record SessionRef(
      UUID id,
      UUID userId,
      String state,
      String objectKey,
      String storageUploadId,
      long reservationBytes) {}

  // Structural: does not filter on deleted_at, because the rows it reaches are exactly the ones
  // that were soft-deleted together. Table and column names are constants, never request data.
  private static final String SUBTREE = """
      WITH RECURSIVE subtree AS (
          SELECT id, 0 AS depth FROM folders WHERE id = ?::uuid AND owner_id = ?::uuid
          UNION ALL
          SELECT f.id, s.depth + 1 FROM folders f
              JOIN subtree s ON f.parent_id = s.id
              WHERE f.owner_id = ?::uuid
      )
      """;

  private static final String FOLDER_ROWS = """
      SELECT true AS is_folder, f.id, f.name AS item_name, f.parent_id AS container_id, f.deleted_at
        FROM folders f
       WHERE f.owner_id = ?::uuid AND f.deleted_at IS NOT NULL
      """;

  private static final String FILE_ROWS = """
      SELECT false AS is_folder, fi.id, fi.display_name AS item_name, fi.folder_id AS container_id,
             fi.deleted_at
        FROM files fi
       WHERE fi.owner_id = ?::uuid AND fi.deleted_at IS NOT NULL
      """;

  // Glued onto the end of a fragment that ends in a word, so each starts with a space. The
  // closing delimiter sits on its own line: a text block strips the indentation of its first
  // line together with that of the others, which would otherwise eat the leading space.
  private static final String FOLDER_IS_ROOT = """
       AND NOT EXISTS (
           SELECT 1 FROM folders p WHERE p.id = f.parent_id AND p.deleted_at IS NOT NULL)
      """;

  private static final String FILE_IS_ROOT = """
       AND NOT EXISTS (
           SELECT 1 FROM folders p WHERE p.id = fi.folder_id AND p.deleted_at IS NOT NULL)
      """;

  private static final String FILES_IN_SUBTREE = """
      SELECT id FROM files WHERE owner_id = ?::uuid AND folder_id IN (SELECT id FROM subtree)""";

  private static final String SESSION_COLUMNS =
      "id, user_id, state, object_key, storage_upload_id, reservation_bytes";

  private final JdbcTemplate jdbc;

  public TrashQueryRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  // ---- Read -----------------------------------------------------------------------------------

  /**
   * Up to {@code limit} roots of the owner's recycle bin, most recently deleted first, continuing
   * after {@code after} when a cursor is supplied.
   */
  public List<TrashRow> list(
      UUID ownerId, boolean folders, boolean files, PageCursor after, int limit) {
    if (!folders && !files) {
      return List.of();
    }
    StringBuilder sql = new StringBuilder("SELECT * FROM (");
    List<Object> parameters = new ArrayList<>();
    if (folders) {
      sql.append(FOLDER_ROWS).append(FOLDER_IS_ROOT);
      parameters.add(ownerId);
    }
    if (folders && files) {
      sql.append(" UNION ALL ");
    }
    if (files) {
      sql.append(FILE_ROWS).append(FILE_IS_ROOT);
      parameters.add(ownerId);
    }
    sql.append(") AS trash");
    if (after != null) {
      sql.append(" WHERE (deleted_at, id) < (?::timestamptz, ?::uuid)");
      parameters.add(timestamp(Instant.parse(after.key())));
      parameters.add(after.id());
    }
    sql.append(" ORDER BY deleted_at DESC, id DESC LIMIT ?");
    parameters.add(limit);
    return jdbc.query(sql.toString(), TrashQueryRepository::mapTrashRow, parameters.toArray());
  }

  /** One soft-deleted item of the owner, whether or not its container is deleted as well. */
  public Optional<TrashRow> findDeleted(UUID ownerId, boolean folder, UUID id) {
    String sql = (folder ? FOLDER_ROWS : FILE_ROWS)
        + (folder ? " AND f.id = ?::uuid" : " AND fi.id = ?::uuid");
    List<TrashRow> rows = jdbc.query(sql, TrashQueryRepository::mapTrashRow, ownerId, id);
    return rows.stream().findFirst();
  }

  public boolean isFolderDeleted(UUID ownerId, UUID folderId) {
    Boolean found = jdbc.queryForObject(
        """
        SELECT EXISTS (
            SELECT 1 FROM folders
             WHERE id = ?::uuid AND owner_id = ?::uuid AND deleted_at IS NOT NULL)
        """,
        Boolean.class,
        folderId,
        ownerId);
    return Boolean.TRUE.equals(found);
  }

  /** Every folder below {@code folderId}, the root first and then level by level. */
  public List<SubtreeFolder> subtreeFolders(UUID ownerId, UUID folderId) {
    return jdbc.query(
        SUBTREE + """
        SELECT f.id, f.parent_id, f.name, f.normalized_name, s.depth
          FROM folders f
          JOIN subtree s ON s.id = f.id
         ORDER BY s.depth, f.id
        """,
        (resultSet, rowNumber) -> new SubtreeFolder(
            resultSet.getObject("id", UUID.class),
            resultSet.getObject("parent_id", UUID.class),
            resultSet.getString("name"),
            resultSet.getString("normalized_name"),
            resultSet.getInt("depth")),
        folderId,
        ownerId,
        ownerId);
  }

  /**
   * True when a live folder other than {@code excludeId} already has this name in the same parent.
   * This is the rule behind the two partial unique indexes, evaluated before rows are made live.
   */
  public boolean liveSiblingHasName(
      UUID ownerId, UUID parentId, String normalizedName, UUID excludeId) {
    Boolean found = jdbc.queryForObject(
        """
        SELECT EXISTS (
            SELECT 1 FROM folders o
             WHERE o.owner_id = ?::uuid
               AND o.deleted_at IS NULL
               AND o.id <> ?::uuid
               AND o.normalized_name = ?
               AND o.parent_id IS NOT DISTINCT FROM ?::uuid)
        """,
        Boolean.class,
        ownerId,
        excludeId,
        normalizedName,
        parentId);
    return Boolean.TRUE.equals(found);
  }

  // ---- Restore --------------------------------------------------------------------------------

  public int restoreFolder(UUID ownerId, UUID folderId, Instant now) {
    return jdbc.update(
        """
        UPDATE folders SET deleted_at = NULL, updated_at = ?
         WHERE id = ?::uuid AND owner_id = ?::uuid AND deleted_at IS NOT NULL
        """,
        timestamp(now),
        folderId,
        ownerId);
  }

  public int restoreFilesInFolder(UUID ownerId, UUID folderId, Instant now) {
    return jdbc.update(
        """
        UPDATE files SET deleted_at = NULL, updated_at = ?
         WHERE folder_id = ?::uuid AND owner_id = ?::uuid AND deleted_at IS NOT NULL
        """,
        timestamp(now),
        folderId,
        ownerId);
  }

  public int restoreFile(UUID ownerId, UUID fileId, Instant now) {
    return jdbc.update(
        """
        UPDATE files SET deleted_at = NULL, updated_at = ?
         WHERE id = ?::uuid AND owner_id = ?::uuid AND deleted_at IS NOT NULL
        """,
        timestamp(now),
        fileId,
        ownerId);
  }

  // ---- Purge ----------------------------------------------------------------------------------

  /** Roots of all recycle bins that were deleted at or before {@code cutoff}, oldest first. */
  public List<PurgeCandidate> purgeCandidates(boolean folder, Instant cutoff, int limit) {
    String sql = folder
        ? """
          SELECT f.id, f.owner_id
            FROM folders f
           WHERE f.deleted_at IS NOT NULL AND f.deleted_at <= ?
          """ + FOLDER_IS_ROOT + " ORDER BY f.deleted_at, f.id LIMIT ?"
        : """
          SELECT fi.id, fi.owner_id
            FROM files fi
           WHERE fi.deleted_at IS NOT NULL AND fi.deleted_at <= ?
          """ + FILE_IS_ROOT + " ORDER BY fi.deleted_at, fi.id LIMIT ?";
    return jdbc.query(
        sql,
        (resultSet, rowNumber) -> new PurgeCandidate(
            folder,
            resultSet.getObject("id", UUID.class),
            resultSet.getObject("owner_id", UUID.class)),
        timestamp(cutoff),
        limit);
  }

  /**
   * True when the item is still a root of its owner's bin and its retention window has ended.
   * The sweep calls this under the owner's tree lock, so a restore that committed first wins.
   */
  public boolean isPurgeable(UUID ownerId, boolean folder, UUID id, Instant cutoff) {
    String sql = folder
        ? """
          SELECT EXISTS (
              SELECT 1 FROM folders f
               WHERE f.id = ?::uuid AND f.owner_id = ?::uuid
                 AND f.deleted_at IS NOT NULL AND f.deleted_at <= ?
          """ + FOLDER_IS_ROOT + ")"
        : """
          SELECT EXISTS (
              SELECT 1 FROM files fi
               WHERE fi.id = ?::uuid AND fi.owner_id = ?::uuid
                 AND fi.deleted_at IS NOT NULL AND fi.deleted_at <= ?
          """ + FILE_IS_ROOT + ")";
    Boolean found = jdbc.queryForObject(sql, Boolean.class, id, ownerId, timestamp(cutoff));
    return Boolean.TRUE.equals(found);
  }

  public List<StoredObject> objectsOfFile(UUID fileId) {
    return jdbc.query(
        """
        SELECT v.object_key, v.size_bytes
          FROM file_versions v
          JOIN files fi ON fi.id = v.file_id
         WHERE fi.id = ?::uuid
        """,
        TrashQueryRepository::mapStoredObject,
        fileId);
  }

  public List<StoredObject> objectsInSubtree(UUID ownerId, UUID folderId) {
    return jdbc.query(
        SUBTREE + """
        SELECT v.object_key, v.size_bytes
          FROM file_versions v
          JOIN files fi ON fi.id = v.file_id
         WHERE fi.owner_id = ?::uuid AND fi.folder_id IN (SELECT id FROM subtree)
        """,
        TrashQueryRepository::mapStoredObject,
        folderId,
        ownerId,
        ownerId,
        ownerId);
  }

  public List<SessionRef> sessionsOfFile(UUID fileId) {
    return jdbc.query(
        "SELECT " + SESSION_COLUMNS + " FROM upload_sessions"
            + " WHERE target_file_id = ?::uuid OR file_id = ?::uuid ORDER BY id",
        TrashQueryRepository::mapSession,
        fileId,
        fileId);
  }

  public List<SessionRef> sessionsInSubtree(UUID ownerId, UUID folderId) {
    return jdbc.query(
        SUBTREE + "SELECT " + SESSION_COLUMNS + " FROM upload_sessions"
            + " WHERE target_folder_id IN (SELECT id FROM subtree)"
            + "    OR target_file_id IN (" + FILES_IN_SUBTREE + ")"
            + "    OR file_id IN (" + FILES_IN_SUBTREE + ") ORDER BY id",
        TrashQueryRepository::mapSession,
        folderId,
        ownerId,
        ownerId,
        ownerId,
        ownerId);
  }

  /** Ends a session that still holds a reservation. Returns 1 when this call was the one. */
  public int expireSession(UUID sessionId, Instant now) {
    return jdbc.update(
        """
        UPDATE upload_sessions
           SET state = 'EXPIRED', storage_upload_id = NULL, updated_at = ?
         WHERE id = ?::uuid AND state IN ('ACTIVE', 'FINALIZING')
        """,
        timestamp(now),
        sessionId);
  }

  /** Sessions that were still aiming at a file: they keep their history but lose the pointer. */
  public int detachSessionsOfFile(UUID fileId, Instant now) {
    return jdbc.update(
        "UPDATE upload_sessions SET target_file_id = NULL, updated_at = ?"
            + " WHERE target_file_id = ?::uuid",
        timestamp(now),
        fileId);
  }

  public int detachSessionsInSubtree(UUID ownerId, UUID folderId, Instant now) {
    return jdbc.update(
        SUBTREE + """
        UPDATE upload_sessions SET target_folder_id = NULL, target_file_id = NULL, updated_at = ?
         WHERE target_folder_id IN (SELECT id FROM subtree)
            OR target_file_id IN (
        """ + FILES_IN_SUBTREE + ")",
        folderId,
        ownerId,
        ownerId,
        timestamp(now),
        ownerId);
  }

  /** Completed sessions that created a file: the row would otherwise keep the file from going. */
  public int deleteSessionsCreatingFile(UUID fileId) {
    return jdbc.update("DELETE FROM upload_sessions WHERE file_id = ?::uuid", fileId);
  }

  public int deleteSessionsCreatingFilesInSubtree(UUID ownerId, UUID folderId) {
    return jdbc.update(
        SUBTREE + "DELETE FROM upload_sessions WHERE file_id IN (" + FILES_IN_SUBTREE + ")",
        folderId,
        ownerId,
        ownerId,
        ownerId);
  }

  public int deleteFileShares(UUID fileId) {
    return jdbc.update(
        "DELETE FROM shares WHERE resource_type = 'FILE' AND resource_id = ?::uuid", fileId);
  }

  public int deleteSharesInSubtree(UUID ownerId, UUID folderId) {
    return jdbc.update(
        SUBTREE + """
        DELETE FROM shares
         WHERE (resource_type = 'FOLDER' AND resource_id IN (SELECT id FROM subtree))
            OR (resource_type = 'FILE' AND resource_id IN (
        """ + FILES_IN_SUBTREE + "))",
        folderId,
        ownerId,
        ownerId,
        ownerId);
  }

  // The pointer from a file to its version has to go before the version rows can be deleted.
  public int clearCurrentVersion(UUID fileId) {
    return jdbc.update("UPDATE files SET current_version_id = NULL WHERE id = ?::uuid", fileId);
  }

  public int clearCurrentVersionsInSubtree(UUID ownerId, UUID folderId) {
    return jdbc.update(
        SUBTREE + """
        UPDATE files SET current_version_id = NULL
         WHERE owner_id = ?::uuid AND folder_id IN (SELECT id FROM subtree)
        """,
        folderId,
        ownerId,
        ownerId,
        ownerId);
  }

  /** Removes the file row; its versions go with it. Returns 1 when the row was still there. */
  public int deleteFile(UUID ownerId, UUID fileId) {
    return jdbc.update(
        "DELETE FROM files WHERE id = ?::uuid AND owner_id = ?::uuid AND deleted_at IS NOT NULL",
        fileId,
        ownerId);
  }

  public int deleteFilesInSubtree(UUID ownerId, UUID folderId) {
    return jdbc.update(
        SUBTREE + "DELETE FROM files WHERE owner_id = ?::uuid"
            + " AND folder_id IN (SELECT id FROM subtree)",
        folderId,
        ownerId,
        ownerId,
        ownerId);
  }

  /** Removes the folder; the foreign keys take the folders and files below it with it. */
  public int deleteFolderSubtree(UUID ownerId, UUID folderId) {
    return jdbc.update(
        "DELETE FROM folders WHERE id = ?::uuid AND owner_id = ?::uuid", folderId, ownerId);
  }

  // ---- Mapping --------------------------------------------------------------------------------

  private static TrashRow mapTrashRow(ResultSet resultSet, int rowNumber) throws SQLException {
    return new TrashRow(
        resultSet.getBoolean("is_folder"),
        resultSet.getObject("id", UUID.class),
        resultSet.getString("item_name"),
        resultSet.getObject("container_id", UUID.class),
        resultSet.getObject("deleted_at", OffsetDateTime.class).toInstant());
  }

  private static StoredObject mapStoredObject(ResultSet resultSet, int rowNumber)
      throws SQLException {
    return new StoredObject(
        resultSet.getString("object_key"), resultSet.getLong("size_bytes"));
  }

  private static SessionRef mapSession(ResultSet resultSet, int rowNumber) throws SQLException {
    return new SessionRef(
        resultSet.getObject("id", UUID.class),
        resultSet.getObject("user_id", UUID.class),
        resultSet.getString("state"),
        resultSet.getString("object_key"),
        resultSet.getString("storage_upload_id"),
        resultSet.getLong("reservation_bytes"));
  }

  private static OffsetDateTime timestamp(Instant instant) {
    return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
  }
}
