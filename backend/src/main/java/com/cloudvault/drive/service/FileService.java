package com.cloudvault.drive.service;

import com.cloudvault.audit.AuditAction;
import com.cloudvault.audit.AuditResourceType;
import com.cloudvault.audit.AuditService;
import com.cloudvault.cache.MetadataCache;
import com.cloudvault.common.ApiException;
import com.cloudvault.common.Names;
import com.cloudvault.common.PatchField;
import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.drive.domain.File;
import com.cloudvault.drive.dto.FileDto;
import com.cloudvault.drive.repository.DriveQueryRepository;
import com.cloudvault.drive.repository.FileRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * File metadata rename / move / delete. Files are created by the upload pipeline (Phase 5); until
 * then only these operations and listings exist.
 */
@Service
public class FileService {

  private final FileRepository files;
  private final FolderService folderService;
  private final DriveQueryRepository queries;
  private final AuditService audit;
  private final CloudVaultProperties properties;
  private final MetadataCache cache;
  private final Clock clock;

  public FileService(
      FileRepository files,
      FolderService folderService,
      DriveQueryRepository queries,
      AuditService audit,
      CloudVaultProperties properties,
      MetadataCache cache,
      Clock clock) {
    this.files = files;
    this.folderService = folderService;
    this.queries = queries;
    this.audit = audit;
    this.properties = properties;
    this.cache = cache;
    this.clock = clock;
  }

  @Transactional
  public FileDto update(
      UUID ownerId, UUID fileId, PatchField<String> displayName, PatchField<UUID> folderId) {
    if (!displayName.isPresent() && !folderId.isPresent()) {
      throw ApiException.validation(
          "body", "At least one of 'displayName' or 'folderId' must be provided.");
    }
    String newName = null;
    String newNormalizedName = null;
    if (displayName.isPresent()) {
      newName = Names.normalize(
          displayName.value(), "displayName", "Display name", properties.drive().maxNameLength());
      newNormalizedName = Names.normalized(newName);
    }

    queries.lockOwnerTree(ownerId);
    File file = requireFile(ownerId, fileId);

    UUID newFolderId = file.getFolderId();
    if (folderId.isPresent()) {
      newFolderId = folderId.value();
      if (newFolderId != null) {
        // A folder the caller does not own is reported exactly like one that does not exist.
        folderService.requireFolder(ownerId, newFolderId);
      }
    }

    Instant now = now();
    if (newName != null && !newName.equals(file.getDisplayName())) {
      String previousName = file.getDisplayName();
      file.rename(newName, newNormalizedName, now);
      audit.record(ownerId, AuditAction.FILE_RENAMED, AuditResourceType.FILE, fileId,
          AuditService.metadata("oldName", previousName, "newName", newName));
    }
    if (folderId.isPresent() && !Objects.equals(newFolderId, file.getFolderId())) {
      UUID previousFolderId = file.getFolderId();
      file.moveTo(newFolderId, now);
      audit.record(ownerId, AuditAction.FILE_MOVED, AuditResourceType.FILE, fileId,
          AuditService.metadata("oldFolderId", previousFolderId, "newFolderId", newFolderId));
    }
    cache.evictOwnerAfterCommit(ownerId);
    return FileDto.of(file);
  }

  @Transactional
  public void delete(UUID ownerId, UUID fileId) {
    File file = requireFile(ownerId, fileId);
    file.softDelete(now());
    audit.record(ownerId, AuditAction.FILE_DELETED, AuditResourceType.FILE, fileId,
        AuditService.metadata("name", file.getDisplayName(), "folderId", file.getFolderId()));
    cache.evictOwnerAfterCommit(ownerId);
  }

  /**
   * Loads a live file the caller owns. A file that does not exist, is deleted, or belongs to
   * somebody else is always reported as "not found" (ADR-003).
   */
  public File requireFile(UUID ownerId, UUID fileId) {
    return files.findByIdAndOwnerId(fileId, ownerId)
        .orElseThrow(() -> ApiException.notFound("File not found."));
  }

  /** PostgreSQL stores microseconds; truncate so responses match what was persisted. */
  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS);
  }
}
