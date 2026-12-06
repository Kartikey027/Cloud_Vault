package com.cloudvault.sharing.repository;

import com.cloudvault.common.PageCursor;
import com.cloudvault.sharing.domain.SharePermission;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * The authorization queries behind shares: what a user may do with one item, whether a file is
 * inside a shared folder, and what has been shared with a user.
 *
 * <p>Every statement is evaluated against the current rows — a share is active only when it is not
 * revoked, not expired and its resource is not soft-deleted. Nothing here is cached: a revocation
 * must take effect on the next request (ADR-009).
 */
@Repository
public class ShareQueryRepository {

  /** One entry of the "shared with me" listing. */
  public record ReceivedShare(
      UUID shareId,
      String resourceType,
      UUID resourceId,
      String resourceName,
      SharePermission permission,
      Instant sharedAt,
      Instant expiresAt,
      String ownerDisplayName) {}

  // A plain constant, not a text block: text blocks strip trailing whitespace, so a fragment
  // could not be glued onto the end of another block without losing the separating space.
  private static final String ACTIVE =
      "s.revoked_at IS NULL AND (s.expires_at IS NULL OR s.expires_at > ?)";

  // The folder that contains a file, then every folder above it. A share on any of those folders
  // covers the file. The chain is structural: a live file never sits under a deleted folder,
  // because deleting a folder soft-deletes its whole subtree.
  private static final String FILE_CHAIN = """
      WITH RECURSIVE chain AS (
          SELECT f.id, f.parent_id
              FROM folders f
              JOIN files fi ON fi.folder_id = f.id
              WHERE fi.id = ?::uuid AND fi.deleted_at IS NULL
          UNION
          SELECT f.id, f.parent_id
              FROM folders f
              JOIN chain c ON f.id = c.parent_id
      )
      """;

  private static final String FOLDER_CHAIN = """
      WITH RECURSIVE chain AS (
          SELECT id, parent_id FROM folders WHERE id = ?::uuid AND deleted_at IS NULL
          UNION
          SELECT f.id, f.parent_id
              FROM folders f
              JOIN chain c ON f.id = c.parent_id
      )
      """;

  private static final String BEST_PERMISSION = """
      SELECT s.permission
          FROM shares s
          WHERE s.recipient_email = ?
            AND %s
            AND %s
          ORDER BY CASE s.permission WHEN 'DOWNLOAD' THEN 0 ELSE 1 END
          LIMIT 1
      """;

  private static final String RECEIVED_SELECT = """
      SELECT s.id, s.resource_type, s.resource_id, s.permission, s.created_at, s.expires_at,
             u.display_name AS owner_name,
             CASE WHEN s.resource_type = 'FILE' THEN fi.display_name ELSE fo.name END AS resource_name
          FROM shares s
          JOIN users u ON u.id = s.creator_id
          LEFT JOIN files fi
              ON s.resource_type = 'FILE' AND fi.id = s.resource_id AND fi.deleted_at IS NULL
          LEFT JOIN folders fo
              ON s.resource_type = 'FOLDER' AND fo.id = s.resource_id AND fo.deleted_at IS NULL
          WHERE s.recipient_email = ?
            AND %s
            AND ((s.resource_type = 'FILE' AND fi.id IS NOT NULL)
                 OR (s.resource_type = 'FOLDER' AND fo.id IS NOT NULL))
      """.formatted(ACTIVE);

  private final JdbcTemplate jdbc;

  public ShareQueryRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The strongest permission a user holds on a file: a share on the file itself or on any folder
   * above it. The file must still exist and not be soft-deleted.
   *
   * <p>A share on the file itself is therefore guarded by its own liveness check: the chain below
   * starts at the file's folder and is empty for a file that is in the bin, which covers an
   * inherited share but says nothing about a share made directly on the file. A file in the bin
   * grants nothing (ADR-010).
   */
  public Optional<SharePermission> permissionOnFile(String recipientEmail, UUID fileId, Instant now) {
    String sql = FILE_CHAIN + BEST_PERMISSION.formatted(ACTIVE, """
        ((s.resource_type = 'FILE' AND s.resource_id = ?::uuid
          AND EXISTS (SELECT 1 FROM files live
                      WHERE live.id = s.resource_id AND live.deleted_at IS NULL))
         OR (s.resource_type = 'FOLDER' AND s.resource_id IN (SELECT id FROM chain)))""");
    return permission(sql, fileId, recipientEmail, now, fileId);
  }

  /** The strongest permission a user holds on a folder: a share on it or on any folder above it. */
  public Optional<SharePermission> permissionOnFolder(
      String recipientEmail, UUID folderId, Instant now) {
    String sql = FOLDER_CHAIN + BEST_PERMISSION.formatted(ACTIVE, """
        (s.resource_type = 'FOLDER' AND s.resource_id IN (SELECT id FROM chain))""");
    return permission(sql, folderId, recipientEmail, now);
  }

  /** True when {@code fileId} is a live file inside the live subtree of {@code folderId}. */
  public boolean fileIsInFolder(UUID folderId, UUID fileId) {
    Boolean found = jdbc.queryForObject(
        """
        WITH RECURSIVE subtree AS (
            SELECT id FROM folders WHERE id = ?::uuid AND deleted_at IS NULL
            UNION
            SELECT f.id FROM folders f
                JOIN subtree s ON f.parent_id = s.id
                WHERE f.deleted_at IS NULL
        )
        SELECT EXISTS (
            SELECT 1 FROM files fi
                WHERE fi.id = ?::uuid AND fi.deleted_at IS NULL
                  AND fi.folder_id IN (SELECT id FROM subtree)
        )
        """,
        Boolean.class,
        folderId,
        fileId);
    return Boolean.TRUE.equals(found);
  }

  /**
   * Active shares addressed to one user, newest first, continuing after {@code after} when a
   * cursor is supplied. Shares whose resource has been deleted are left out.
   */
  public List<ReceivedShare> received(
      String recipientEmail, Instant now, PageCursor after, int limit) {
    StringBuilder sql = new StringBuilder(RECEIVED_SELECT);
    List<Object> parameters = new java.util.ArrayList<>();
    parameters.add(recipientEmail);
    parameters.add(timestamp(now));
    if (after != null) {
      sql.append(" AND (s.created_at, s.id) < (?::timestamptz, ?::uuid)");
      parameters.add(timestamp(Instant.parse(after.key())));
      parameters.add(after.id());
    }
    sql.append(" ORDER BY s.created_at DESC, s.id DESC LIMIT ?");
    parameters.add(limit);
    return jdbc.query(sql.toString(), ShareQueryRepository::mapReceived, parameters.toArray());
  }

  private Optional<SharePermission> permission(
      String sql, UUID resourceId, String recipientEmail, Instant now, UUID... extra) {
    List<Object> parameters = new java.util.ArrayList<>();
    parameters.add(resourceId);
    parameters.add(recipientEmail);
    parameters.add(timestamp(now));
    parameters.addAll(List.of(extra));
    List<SharePermission> rows =
        jdbc.query(sql, (resultSet, rowNumber) -> SharePermission.valueOf(resultSet.getString(1)),
            parameters.toArray());
    return rows.stream().findFirst();
  }

  private static ReceivedShare mapReceived(ResultSet resultSet, int rowNumber) throws SQLException {
    return new ReceivedShare(
        resultSet.getObject("id", UUID.class),
        resultSet.getString("resource_type"),
        resultSet.getObject("resource_id", UUID.class),
        resultSet.getString("resource_name"),
        SharePermission.valueOf(resultSet.getString("permission")),
        resultSet.getObject("created_at", OffsetDateTime.class).toInstant(),
        resultSet.getObject("expires_at", OffsetDateTime.class) == null
            ? null
            : resultSet.getObject("expires_at", OffsetDateTime.class).toInstant(),
        resultSet.getString("owner_name"));
  }

  private static OffsetDateTime timestamp(Instant instant) {
    return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
  }
}
