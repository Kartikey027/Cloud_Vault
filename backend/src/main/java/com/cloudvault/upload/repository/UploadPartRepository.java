package com.cloudvault.upload.repository;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Parts the application streamed itself. Parts sent straight to the store are not recorded here. */
@Repository
public class UploadPartRepository {

  private static final String UPSERT = """
      INSERT INTO upload_parts (upload_session_id, part_number, size_bytes, checksum, etag)
      SELECT ?, ?, ?, ?, ?
      WHERE EXISTS (SELECT 1 FROM upload_sessions WHERE id = ? AND state = 'ACTIVE')
      ON CONFLICT (upload_session_id, part_number) DO UPDATE
          SET size_bytes = EXCLUDED.size_bytes,
              checksum = EXCLUDED.checksum,
              etag = EXCLUDED.etag,
              created_at = now()
      """;

  private final JdbcTemplate jdbc;

  public UploadPartRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Recording the same part number again replaces the previous row: re-uploads are idempotent.
   *
   * @return {@code false} when the session is no longer ACTIVE, so a part that lost a race with
   *     abort, expiry or completion is not recorded as if it were still part of the upload
   */
  public boolean upsert(UUID sessionId, int partNumber, long size, String checksum, String eTag) {
    return jdbc.update(UPSERT, sessionId, partNumber, size, checksum, eTag, sessionId) == 1;
  }

  public List<UploadPartRow> findBySessionId(UUID sessionId) {
    return jdbc.query(
        "SELECT part_number, size_bytes, checksum, etag FROM upload_parts "
            + "WHERE upload_session_id = ? ORDER BY part_number",
        (resultSet, rowNumber) -> new UploadPartRow(
            resultSet.getInt("part_number"),
            resultSet.getLong("size_bytes"),
            resultSet.getString("checksum"),
            resultSet.getString("etag")),
        sessionId);
  }

  /** Bytes streamed through the API so far. Parts sent straight to the store are not counted. */
  public long sumSizes(UUID sessionId) {
    Long sum = jdbc.queryForObject(
        "SELECT coalesce(sum(size_bytes), 0) FROM upload_parts WHERE upload_session_id = ?",
        Long.class,
        sessionId);
    return sum == null ? 0L : sum;
  }

  public void deleteBySessionId(UUID sessionId) {
    jdbc.update("DELETE FROM upload_parts WHERE upload_session_id = ?", sessionId);
  }

  public record UploadPartRow(int partNumber, long size, String checksum, String eTag) {}
}
