package com.cloudvault.drive.service;

import com.cloudvault.audit.AuditAction;
import com.cloudvault.audit.AuditResourceType;
import com.cloudvault.audit.AuditService;
import com.cloudvault.cache.MetadataCache;
import com.cloudvault.common.ApiException;
import com.cloudvault.common.Names;
import com.cloudvault.common.PatchField;
import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.drive.domain.Folder;
import com.cloudvault.drive.dto.FolderDto;
import com.cloudvault.drive.repository.DriveQueryRepository;
import com.cloudvault.drive.repository.FolderRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Folder create / rename / move / delete. Structural changes run under a per-owner advisory lock so
 * that validation and the write see a stable tree (ADR-002).
 */
@Service
public class FolderService {

  private final FolderRepository folders;
  private final DriveQueryRepository queries;
  private final AuditService audit;
  private final CloudVaultProperties properties;
  private final MetadataCache cache;
  private final Clock clock;

  public FolderService(
      FolderRepository folders,
      DriveQueryRepository queries,
      AuditService audit,
      CloudVaultProperties properties,
      MetadataCache cache,
      Clock clock) {
    this.folders = folders;
    this.queries = queries;
    this.audit = audit;
    this.properties = properties;
    this.cache = cache;
    this.clock = clock;
  }

  @Transactional
  public FolderDto create(UUID ownerId, String rawName, UUID parentId) {
    String name = Names.normalize(rawName, "name", "Name", properties.drive().maxNameLength());
    String normalizedName = Names.normalized(name);

    queries.lockOwnerTree(ownerId);
    if (parentId != null) {
      requireFolder(ownerId, parentId);
      requireDepth(queries.depthOf(ownerId, parentId) + 1);
    }
    requireUniqueName(ownerId, parentId, normalizedName, null);

    Folder folder = new Folder(UUID.randomUUID(), ownerId, parentId, name, normalizedName, now());
    folders.saveAndFlush(folder);
    audit.record(ownerId, AuditAction.FOLDER_CREATED, AuditResourceType.FOLDER, folder.getId(),
        AuditService.metadata("name", name, "parentId", parentId));
    cache.evictOwnerAfterCommit(ownerId);
    return FolderDto.of(folder);
  }

  @Transactional
  public FolderDto update(
      UUID ownerId, UUID folderId, PatchField<String> name, PatchField<UUID> parentId) {
    if (!name.isPresent() && !parentId.isPresent()) {
      throw ApiException.validation(
          "body", "At least one of 'name' or 'parentId' must be provided.");
    }
    String newName = null;
    String newNormalizedName = null;
    if (name.isPresent()) {
      newName = Names.normalize(name.value(), "name", "Name", properties.drive().maxNameLength());
      newNormalizedName = Names.normalized(newName);
    }

    queries.lockOwnerTree(ownerId);
    Folder folder = requireFolder(ownerId, folderId);

    UUID newParentId = folder.getParentId();
    if (parentId.isPresent()) {
      newParentId = parentId.value();
      if (newParentId != null) {
        if (newParentId.equals(folderId)
            || queries.isSelfOrDescendant(ownerId, folderId, newParentId)) {
          throw invalidMove();
        }
        // A parent the caller does not own is reported exactly like one that does not exist.
        requireFolder(ownerId, newParentId);
      }
    }

    // A case-only change still updates the display name; uniqueness is decided on the lower-cased form.
    boolean renamed = newName != null && !newName.equals(folder.getName());
    boolean moved = parentId.isPresent() && !Objects.equals(newParentId, folder.getParentId());
    if (moved) {
      // The whole subtree travels with the folder, so its height counts from the new parent.
      int parentDepth = newParentId == null ? 0 : queries.depthOf(ownerId, newParentId);
      int height = queries.subtreeHeight(ownerId, folderId, properties.drive().maxDepth() + 1);
      requireDepth(parentDepth + height);
    }
    if (renamed || moved) {
      requireUniqueName(
          ownerId,
          newParentId,
          newNormalizedName != null ? newNormalizedName : folder.getNormalizedName(),
          folderId);
    }

    Instant now = now();
    if (renamed) {
      String previousName = folder.getName();
      folder.rename(newName, newNormalizedName, now);
      audit.record(ownerId, AuditAction.FOLDER_RENAMED, AuditResourceType.FOLDER, folderId,
          AuditService.metadata("oldName", previousName, "newName", newName));
    }
    if (moved) {
      UUID previousParentId = folder.getParentId();
      folder.moveTo(newParentId, now);
      audit.record(ownerId, AuditAction.FOLDER_MOVED, AuditResourceType.FOLDER, folderId,
          AuditService.metadata("oldParentId", previousParentId, "newParentId", newParentId));
    }
    cache.evictOwnerAfterCommit(ownerId);
    return FolderDto.of(folder);
  }

  /** Soft-deletes the folder and its whole subtree: nested folders and the files inside them. */
  @Transactional
  public void delete(UUID ownerId, UUID folderId) {
    queries.lockOwnerTree(ownerId);
    Folder folder = requireFolder(ownerId, folderId);

    Instant now = now();
    int folderCount = queries.softDeleteFolderSubtree(ownerId, folderId, now);
    int fileCount = queries.softDeleteFilesInSubtree(ownerId, folderId, now);
    folder.softDelete(now);
    audit.record(ownerId, AuditAction.FOLDER_DELETED, AuditResourceType.FOLDER, folderId,
        AuditService.metadata("name", folder.getName(), "folders", folderCount, "files", fileCount));
    cache.evictOwnerAfterCommit(ownerId);
  }

  /**
   * Loads a live folder the caller owns. A folder that does not exist, is deleted, or belongs to
   * somebody else is always reported as "not found" so ids cannot be probed (ADR-003).
   */
  public Folder requireFolder(UUID ownerId, UUID folderId) {
    return folders.findByIdAndOwnerId(folderId, ownerId)
        .orElseThrow(() -> ApiException.notFound("Folder not found."));
  }

  private void requireUniqueName(
      UUID ownerId, UUID parentId, String normalizedName, UUID excludeId) {
    boolean exists;
    if (excludeId == null) {
      exists = parentId == null
          ? folders.existsByOwnerIdAndParentIdIsNullAndNormalizedName(ownerId, normalizedName)
          : folders.existsByOwnerIdAndParentIdAndNormalizedName(ownerId, parentId, normalizedName);
    } else {
      exists = parentId == null
          ? folders.existsByOwnerIdAndParentIdIsNullAndNormalizedNameAndIdNot(
              ownerId, normalizedName, excludeId)
          : folders.existsByOwnerIdAndParentIdAndNormalizedNameAndIdNot(
              ownerId, parentId, normalizedName, excludeId);
    }
    if (exists) {
      throw ApiException.conflict(
          "folder.name.duplicate",
          "A folder with this name already exists in the destination folder.");
    }
  }

  /**
   * A tree deeper than {@code cloudvault.drive.max-depth} makes every ancestor walk — listing a
   * path, resolving a share, restoring a subtree — longer, so the limit is enforced where the tree
   * changes, under the lock that already serialises structural edits.
   */
  private void requireDepth(int depth) {
    int maxDepth = properties.drive().maxDepth();
    if (depth > maxDepth) {
      throw ApiException.conflict(
          "folder.too_deep",
          "Folders cannot be nested more than " + maxDepth + " levels deep.");
    }
  }

  private static ApiException invalidMove() {
    return ApiException.conflict(
        "folder.invalid_move", "A folder cannot be moved into itself or one of its descendants.");
  }

  /** PostgreSQL stores microseconds; truncate so responses match what was persisted. */
  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS);
  }
}
