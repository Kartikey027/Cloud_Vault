package com.cloudvault.drive.repository;

import com.cloudvault.common.PageCursor;
import com.cloudvault.common.SortField;
import com.cloudvault.common.SortOrder;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Repository;

/**
 * The SQL that JPA cannot express: keyset listings, search, recursive subtree operations and the
 * per-owner advisory lock. Every statement filters on {@code owner_id} and {@code deleted_at IS
 * NULL}; table and column names come from constants, never from request data.
 */
@Repository
public class DriveQueryRepository {

  /** One row of a listing: either a folder or a file. */
  public record DriveRow(
      boolean folder,
      UUID id,
      UUID containerId,
      String name,
      String normalizedName,
      String state,
      UUID currentVersionId,
      Instant createdAt,
      Instant updatedAt) {}

  /** What to list: one container (root or a folder) or, for search, the whole drive. */
  public record Target(boolean search, boolean root, UUID containerId, String searchPattern) {

    public static Target container(UUID containerId) {
      return new Target(false, containerId == null, containerId, null);
    }

    public static Target search(String pattern) {
      return new Target(true, false, null, pattern);
    }
  }

  private static final String FOLDER = "folders";
  private static final String FILE = "files";

  private static final String FOLDER_PROJECTION = """
      id, parent_id AS container_id, name AS item_name, normalized_name,
      NULL::varchar(32) AS state, NULL::uuid AS current_version_id, created_at, updated_at
      """;
  private static final String FILE_PROJECTION = """
      id, folder_id AS container_id, display_name AS item_name, normalized_name,
      state, current_version_id, created_at, updated_at
      """;

  // The subtree is structural and deliberately does not filter on deleted_at: the folder
  // statement below marks these rows deleted, and the file statement that follows must still
  // see the same subtree. Only the rows actually updated are restricted to live ones.
  private static final String SUBTREE = """
      WITH RECURSIVE subtree AS (
          SELECT id FROM folders WHERE id = ?::uuid AND owner_id = ?::uuid
          UNION
          SELECT f.id FROM folders f
              JOIN subtree s ON f.parent_id = s.id
              WHERE f.owner_id = ?::uuid
      )
      """;

  // Folders shared with one user, plus everything below them (Phase 7, ADR-009).
  private static final String SHARED_FOLDERS = """
      WITH RECURSIVE shared_folders AS (
          SELECT f.id FROM folders f
              JOIN shares s ON s.resource_type = 'FOLDER' AND s.resource_id = f.id
              WHERE s.recipient_email = ?
                AND s.revoked_at IS NULL
                AND (s.expires_at IS NULL OR s.expires_at > ?)
                AND f.deleted_at IS NULL
          UNION
          SELECT f.id FROM folders f
              JOIN shared_folders sf ON f.parent_id = sf.id
              WHERE f.deleted_at IS NULL
      )
      """;

  private static final ResultSetExtractor<Object> IGNORE_RESULT = resultSet -> null;

  private final JdbcTemplate jdbc;

  public DriveQueryRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Serialises structural changes (create, move, delete) for one owner until the transaction ends.
   * This is what makes the cycle check safe against two concurrent moves.
   */
  public void lockOwnerTree(UUID ownerId) {
    jdbc.query(
        "SELECT pg_advisory_xact_lock(hashtext(?))",
        IGNORE_RESULT,
        "cloudvault:drive:" + ownerId);
  }

  /** True when {@code candidateId} is {@code folderId} itself or one of its descendants. */
  public boolean isSelfOrDescendant(UUID ownerId, UUID folderId, UUID candidateId) {
    Boolean found = jdbc.queryForObject(
        """
        WITH RECURSIVE ancestors AS (
            SELECT id, parent_id FROM folders WHERE id = ?::uuid AND owner_id = ?::uuid
            UNION
            SELECT f.id, f.parent_id FROM folders f
                JOIN ancestors a ON f.id = a.parent_id
                WHERE f.owner_id = ?::uuid
        )
        SELECT EXISTS (SELECT 1 FROM ancestors WHERE id = ?::uuid)
        """,
        Boolean.class,
        candidateId,
        ownerId,
        ownerId,
        folderId);
    return Boolean.TRUE.equals(found);
  }

  /**
   * How many folders there are from the root down to {@code folderId}, itself included: a folder
   * in the root has depth 1. The recursion is over {@code (id, parent_id)} pairs, so it ends even
   * if the rows ever contained a cycle.
   */
  public int depthOf(UUID ownerId, UUID folderId) {
    Integer depth = jdbc.queryForObject(
        """
        WITH RECURSIVE chain AS (
            SELECT id, parent_id FROM folders WHERE id = ?::uuid AND owner_id = ?::uuid
            UNION
            SELECT f.id, f.parent_id FROM folders f
                JOIN chain c ON f.id = c.parent_id
                WHERE f.owner_id = ?::uuid
        )
        SELECT count(*) FROM chain
        """,
        Integer.class,
        folderId,
        ownerId,
        ownerId);
    return depth == null ? 0 : depth;
  }

  /**
   * How many levels the subtree under {@code folderId} has, itself included: a folder with no
   * subfolders has height 1. The walk stops after {@code limit} levels, which is all a depth check
   * needs and bounds the work whatever the rows look like.
   */
  public int subtreeHeight(UUID ownerId, UUID folderId, int limit) {
    Integer height = jdbc.queryForObject(
        """
        WITH RECURSIVE subtree AS (
            SELECT id, 1 AS level FROM folders WHERE id = ?::uuid AND owner_id = ?::uuid
            UNION ALL
            SELECT f.id, s.level + 1 FROM folders f
                JOIN subtree s ON f.parent_id = s.id
                WHERE f.owner_id = ?::uuid AND s.level < ?
        )
        SELECT coalesce(max(level), 0) FROM subtree
        """,
        Integer.class,
        folderId,
        ownerId,
        ownerId,
        limit);
    return height == null ? 0 : height;
  }

  /** Soft-deletes {@code folderId} and every folder below it; returns the number of folders. */
  public int softDeleteFolderSubtree(UUID ownerId, UUID folderId, Instant now) {
    return jdbc.update(
        SUBTREE + "UPDATE folders SET deleted_at = ?, updated_at = ? "
            + "WHERE id IN (SELECT id FROM subtree) AND deleted_at IS NULL",
        folderId,
        ownerId,
        ownerId,
        OffsetDateTime.ofInstant(now, ZoneOffset.UTC),
        OffsetDateTime.ofInstant(now, ZoneOffset.UTC));
  }

  /** Soft-deletes every file inside the subtree of {@code folderId}; returns the number of files. */
  public int softDeleteFilesInSubtree(UUID ownerId, UUID folderId, Instant now) {
    return jdbc.update(
        SUBTREE + "UPDATE files SET deleted_at = ?, updated_at = ? "
            + "WHERE folder_id IN (SELECT id FROM subtree) AND owner_id = ?::uuid "
            + "AND deleted_at IS NULL",
        folderId,
        ownerId,
        ownerId,
        OffsetDateTime.ofInstant(now, ZoneOffset.UTC),
        OffsetDateTime.ofInstant(now, ZoneOffset.UTC),
        ownerId);
  }

  /**
   * Returns up to {@code limit} rows of one part of the stream (folders or files), continuing after
   * {@code after} when a cursor is supplied.
   */
  public List<DriveRow> list(
      UUID ownerId,
      boolean folders,
      Target target,
      SortField sort,
      SortOrder order,
      PageCursor after,
      int limit) {
    String table = folders ? FOLDER : FILE;
    String projection = folders ? FOLDER_PROJECTION : FILE_PROJECTION;
    String containerColumn = folders ? "parent_id" : "folder_id";
    String direction = order == SortOrder.ASC ? "ASC" : "DESC";
    String comparator = order == SortOrder.ASC ? ">" : "<";

    StringBuilder sql = new StringBuilder("SELECT ").append(projection)
        .append(" FROM ").append(table)
        .append(" WHERE owner_id = ?::uuid AND deleted_at IS NULL");
    List<Object> parameters = new ArrayList<>();
    parameters.add(ownerId);

    if (target.search()) {
      sql.append(" AND normalized_name LIKE ? ESCAPE '\\'");
      parameters.add(target.searchPattern());
    } else if (target.root()) {
      sql.append(" AND ").append(containerColumn).append(" IS NULL");
    } else {
      sql.append(" AND ").append(containerColumn).append(" = ?::uuid");
      parameters.add(target.containerId());
    }

    if (after != null) {
      if (sort == SortField.NAME) {
        sql.append(" AND (normalized_name COLLATE \"C\", id) ")
            .append(comparator)
            .append(" (?::text COLLATE \"C\", ?::uuid)");
        parameters.add(after.key());
      } else {
        sql.append(" AND (created_at, id) ")
            .append(comparator)
            .append(" (?::timestamptz, ?::uuid)");
        parameters.add(OffsetDateTime.ofInstant(Instant.parse(after.key()), ZoneOffset.UTC));
      }
      parameters.add(after.id());
    }

    String orderColumn =
        sort == SortField.NAME ? "normalized_name COLLATE \"C\"" : "created_at";
    sql.append(" ORDER BY ").append(orderColumn).append(' ').append(direction)
        .append(", id ").append(direction)
        .append(" LIMIT ?");
    parameters.add(limit);

    return jdbc.query(sql.toString(), (resultSet, rowNumber) -> mapRow(resultSet, folders),
        parameters.toArray());
  }

  /**
   * Search across the caller's own items and everything currently shared with them. Shares are
   * evaluated against {@code now} on every call and the result is never cached, so revoking a
   * share removes the item from the next search (ADR-009).
   */
  public List<DriveRow> listAccessible(
      UUID ownerId,
      String recipientEmail,
      boolean folders,
      String searchPattern,
      SortField sort,
      SortOrder order,
      PageCursor after,
      int limit,
      Instant now) {
    String direction = order == SortOrder.ASC ? "ASC" : "DESC";
    String comparator = order == SortOrder.ASC ? ">" : "<";
    OffsetDateTime nowTimestamp = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);

    StringBuilder sql = new StringBuilder(SHARED_FOLDERS)
        .append("SELECT ").append(folders ? FOLDER_PROJECTION : FILE_PROJECTION)
        .append(" FROM ").append(folders ? FOLDER : FILE)
        .append(" WHERE deleted_at IS NULL AND normalized_name LIKE ? ESCAPE '\\'");
    List<Object> parameters = new ArrayList<>();
    parameters.add(recipientEmail);
    parameters.add(nowTimestamp);
    parameters.add(searchPattern);
    if (folders) {
      sql.append(" AND (owner_id = ?::uuid OR id IN (SELECT id FROM shared_folders))");
      parameters.add(ownerId);
    } else {
      sql.append(" AND (owner_id = ?::uuid OR folder_id IN (SELECT id FROM shared_folders)"
          + " OR id IN (SELECT resource_id FROM shares WHERE resource_type = 'FILE'"
          + " AND recipient_email = ? AND revoked_at IS NULL"
          + " AND (expires_at IS NULL OR expires_at > ?)))");
      parameters.add(ownerId);
      parameters.add(recipientEmail);
      parameters.add(nowTimestamp);
    }
    if (after != null) {
      if (sort == SortField.NAME) {
        sql.append(" AND (normalized_name COLLATE \"C\", id) ")
            .append(comparator)
            .append(" (?::text COLLATE \"C\", ?::uuid)");
        parameters.add(after.key());
      } else {
        sql.append(" AND (created_at, id) ")
            .append(comparator)
            .append(" (?::timestamptz, ?::uuid)");
        parameters.add(OffsetDateTime.ofInstant(Instant.parse(after.key()), ZoneOffset.UTC));
      }
      parameters.add(after.id());
    }
    String orderColumn =
        sort == SortField.NAME ? "normalized_name COLLATE \"C\"" : "created_at";
    sql.append(" ORDER BY ").append(orderColumn).append(' ').append(direction)
        .append(", id ").append(direction)
        .append(" LIMIT ?");
    parameters.add(limit);

    return jdbc.query(sql.toString(), (resultSet, rowNumber) -> mapRow(resultSet, folders),
        parameters.toArray());
  }

  private static DriveRow mapRow(ResultSet resultSet, boolean folders) throws SQLException {
    return new DriveRow(
        folders,
        resultSet.getObject("id", UUID.class),
        resultSet.getObject("container_id", UUID.class),
        resultSet.getString("item_name"),
        resultSet.getString("normalized_name"),
        resultSet.getString("state"),
        resultSet.getObject("current_version_id", UUID.class),
        resultSet.getObject("created_at", OffsetDateTime.class).toInstant(),
        resultSet.getObject("updated_at", OffsetDateTime.class).toInstant());
  }
}
