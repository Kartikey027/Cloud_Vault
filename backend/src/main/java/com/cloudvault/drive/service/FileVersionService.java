package com.cloudvault.drive.service;

import com.cloudvault.audit.AuditAction;
import com.cloudvault.audit.AuditResourceType;
import com.cloudvault.audit.AuditService;
import com.cloudvault.cache.MetadataCache;
import com.cloudvault.common.ApiException;
import com.cloudvault.common.PageCursor;
import com.cloudvault.common.PageRequest;
import com.cloudvault.common.SortField;
import com.cloudvault.common.SortOrder;
import com.cloudvault.drive.domain.File;
import com.cloudvault.drive.dto.FileDto;
import com.cloudvault.drive.dto.VersionPageResponse;
import com.cloudvault.drive.repository.DriveQueryRepository;
import com.cloudvault.drive.repository.FileRepository;
import com.cloudvault.sharing.service.ShareAccessService;
import com.cloudvault.versions.domain.FileVersion;
import com.cloudvault.versions.dto.FileVersionDto;
import com.cloudvault.versions.repository.FileVersionQueryRepository;
import com.cloudvault.versions.repository.FileVersionQueryRepository.VersionRow;
import com.cloudvault.versions.repository.FileVersionRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The version history of a file: what was uploaded, newest first, and which version a download
 * returns.
 *
 * <p>A version row is never changed. Uploading a new version appends a row (upload pipeline) and
 * restoring an earlier one moves {@code files.current_version_id} back to it — the object is not
 * copied and no version number is reused. See ADR-010.
 */
@Service
public class FileVersionService {

  private static final String SCOPE_PREFIX = "versions:";

  private final FileRepository files;
  private final FileVersionRepository versions;
  private final FileVersionQueryRepository versionQueries;
  private final DriveQueryRepository queries;
  private final ShareAccessService access;
  private final AuditService audit;
  private final MetadataCache cache;
  private final Clock clock;

  public FileVersionService(
      FileRepository files,
      FileVersionRepository versions,
      FileVersionQueryRepository versionQueries,
      DriveQueryRepository queries,
      ShareAccessService access,
      AuditService audit,
      MetadataCache cache,
      Clock clock) {
    this.files = files;
    this.versions = versions;
    this.versionQueries = versionQueries;
    this.queries = queries;
    this.access = access;
    this.audit = audit;
    this.cache = cache;
    this.clock = clock;
  }

  /**
   * The versions of one file, newest first. The owner may always read them; anybody else needs an
   * active share on the file or on a folder above it (ADR-009), and a file that is deleted or does
   * not exist is reported as "not found" so ids cannot be probed.
   */
  @Transactional(readOnly = true)
  public VersionPageResponse list(
      UUID callerId, String callerEmail, UUID fileId, PageRequest page) {
    String scope = SCOPE_PREFIX + fileId;
    PageCursor cursor = page.cursor();
    if (cursor != null) {
      cursor.requireMatching(scope, SortField.VERSION_NUMBER, SortOrder.DESC);
    }
    if (files.findByIdAndOwnerId(fileId, callerId).isEmpty()
        && access.permissionOnFile(callerEmail, fileId).isEmpty()) {
      throw ApiException.notFound("File not found.");
    }

    int limit = page.limit();
    List<VersionRow> rows = versionQueries.page(fileId, cursor, limit + 1);
    boolean more = rows.size() > limit;
    List<VersionRow> pageRows = rows.subList(0, Math.min(rows.size(), limit));
    List<FileVersionDto> items = pageRows.stream()
        .map(row -> new FileVersionDto(
            row.id(), row.versionNumber(), row.sizeBytes(), row.sha256(), row.contentType(),
            row.createdAt(), row.current()))
        .toList();
    String nextCursor = null;
    if (more) {
      VersionRow last = pageRows.get(pageRows.size() - 1);
      nextCursor = new PageCursor(
          scope, SortField.VERSION_NUMBER, SortOrder.DESC, 0, last.id(),
          Integer.toString(last.versionNumber())).encode();
    }
    return new VersionPageResponse(items, nextCursor);
  }

  /**
   * Makes an earlier version the current one. Owner-only: a version of a file the caller does not
   * own, or a version id that belongs to another file, is reported as "not found".
   */
  @Transactional
  public FileDto restore(UUID ownerId, UUID fileId, UUID versionId) {
    queries.lockOwnerTree(ownerId);
    File file = files.findByIdAndOwnerId(fileId, ownerId)
        .orElseThrow(() -> ApiException.notFound("File not found."));
    FileVersion version = versions.findByIdAndFileId(versionId, fileId)
        .orElseThrow(() -> ApiException.notFound("Version not found."));
    if (!versionId.equals(file.getCurrentVersionId())) {
      UUID previous = file.getCurrentVersionId();
      file.attachVersion(versionId, now());
      audit.record(
          ownerId,
          AuditAction.FILE_VERSION_RESTORED,
          AuditResourceType.FILE,
          fileId,
          AuditService.metadata(
              "fromVersionId", previous,
              "toVersionId", versionId,
              "toVersionNumber", version.getVersionNumber()));
      cache.evictOwnerAfterCommit(ownerId);
    }
    return FileDto.of(file);
  }

  /** PostgreSQL stores microseconds; truncate so responses match what was persisted. */
  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS);
  }
}
