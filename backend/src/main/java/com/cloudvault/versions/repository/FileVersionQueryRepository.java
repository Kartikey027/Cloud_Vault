package com.cloudvault.versions.repository;

import com.cloudvault.common.PageCursor;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Keyset pages of a file's version history. */
@Repository
public class FileVersionQueryRepository {

  /** One version row, with the file's current version resolved in the same query. */
  public record VersionRow(
      UUID id,
      int versionNumber,
      long sizeBytes,
      String sha256,
      String contentType,
      Instant createdAt,
      boolean current) {}

  private final JdbcTemplate jdbc;

  public FileVersionQueryRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Up to {@code limit} versions of one file, newest first, continuing after {@code after}.
   *
   * <p>Version numbers are unique per file, so the number alone is a stable keyset and the order
   * is exactly the order in which the versions were uploaded.
   */
  public List<VersionRow> page(UUID fileId, PageCursor after, int limit) {
    StringBuilder sql = new StringBuilder("""
        SELECT v.id, v.version_number, v.size_bytes, v.sha256, v.content_type, v.created_at,
               v.id = f.current_version_id AS is_current
          FROM file_versions v
          JOIN files f ON f.id = v.file_id
         WHERE v.file_id = ?::uuid
        """);
    List<Object> parameters = new ArrayList<>();
    parameters.add(fileId);
    if (after != null) {
      sql.append(" AND v.version_number < ?");
      parameters.add(versionNumberOf(after));
    }
    sql.append(" ORDER BY v.version_number DESC LIMIT ?");
    parameters.add(limit);
    return jdbc.query(sql.toString(), FileVersionQueryRepository::map, parameters.toArray());
  }

  /** Decoding already rejected a key that is not a number, so this cannot fail here. */
  private static int versionNumberOf(PageCursor cursor) {
    return Integer.parseInt(cursor.key());
  }

  private static VersionRow map(ResultSet resultSet, int rowNumber) throws SQLException {
    return new VersionRow(
        resultSet.getObject("id", UUID.class),
        resultSet.getInt("version_number"),
        resultSet.getLong("size_bytes"),
        resultSet.getString("sha256"),
        resultSet.getString("content_type"),
        resultSet.getObject("created_at", OffsetDateTime.class).toInstant(),
        resultSet.getBoolean("is_current"));
  }
}
