package com.cloudvault.jobs.repository;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * The measurements the server takes of a version's object. They live beside {@code file_versions},
 * whose rows are immutable (ADR-010), and are written once per version.
 */
@Repository
public class VersionMetadataRepository {

  private final JdbcTemplate jdbc;
  private final Clock clock;

  public VersionMetadataRepository(JdbcTemplate jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  /** One version of a file. */
  public record VersionRef(UUID id, String objectKey) {}

  /**
   * Versions whose client declared no checksum and that have not been measured yet, oldest first.
   */
  public List<VersionRef> versionsWithoutMetadata(int limit) {
    return jdbc.query(
        """
        SELECT v.id, v.object_key
          FROM file_versions v
         WHERE v.sha256 IS NULL
           AND NOT EXISTS (SELECT 1 FROM file_version_metadata m WHERE m.version_id = v.id)
         ORDER BY v.created_at, v.id
         LIMIT ?
        """,
        (resultSet, rowNumber) -> new VersionRef(
            resultSet.getObject("id", UUID.class), resultSet.getString("object_key")),
        limit);
  }

  /** @return false when another worker measured the same version first */
  public boolean saveMetadata(UUID versionId, String sha256, String contentType) {
    Instant now = clock.instant();
    return jdbc.update(
        """
        INSERT INTO file_version_metadata (version_id, sha256, detected_content_type, extracted_at)
        VALUES (?, ?, ?, ?)
        ON CONFLICT (version_id) DO NOTHING
        """,
        versionId, sha256, contentType, OffsetDateTime.ofInstant(now, ZoneOffset.UTC)) == 1;
  }
}
