package com.cloudvault.drive.service;

import com.cloudvault.audit.AuditAction;
import com.cloudvault.audit.AuditResourceType;
import com.cloudvault.audit.AuditService;
import com.cloudvault.cache.MetadataCache;
import com.cloudvault.common.ApiException;
import com.cloudvault.common.Names;
import com.cloudvault.common.PageCursor;
import com.cloudvault.common.PageRequest;
import com.cloudvault.common.SortField;
import com.cloudvault.common.SortOrder;
import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.drive.dto.FileDto;
import com.cloudvault.drive.dto.FolderDto;
import com.cloudvault.drive.dto.TrashItemDto;
import com.cloudvault.drive.dto.TrashResponse;
import com.cloudvault.drive.repository.DriveQueryRepository;
import com.cloudvault.drive.repository.FileRepository;
import com.cloudvault.drive.repository.FolderRepository;
import com.cloudvault.drive.repository.TrashQueryRepository;
import com.cloudvault.drive.repository.TrashQueryRepository.SubtreeFolder;
import com.cloudvault.drive.repository.TrashQueryRepository.TrashRow;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The recycle bin: what the caller deleted and how to bring it back (ADR-010).
 *
 * <p>Deleting is unchanged — an item is marked deleted and disappears from every listing. It stays
 * restorable for {@code cloudvault.retention.trash-ttl}; the sweep in
 * {@link com.cloudvault.retention.RetentionService} removes it afterwards. A deleted folder is one
 * entry of the bin, not one entry per descendant, and restoring it restores the whole subtree.
 */
@Service
public class TrashService {

  private static final String SCOPE_PREFIX = "trash:";

  private final TrashQueryRepository trash;
  private final FileRepository files;
  private final FolderRepository folders;
  private final DriveQueryRepository queries;
  private final AuditService audit;
  private final MetadataCache cache;
  private final CloudVaultProperties properties;
  private final Clock clock;

  public TrashService(
      TrashQueryRepository trash,
      FileRepository files,
      FolderRepository folders,
      DriveQueryRepository queries,
      AuditService audit,
      MetadataCache cache,
      CloudVaultProperties properties,
      Clock clock) {
    this.trash = trash;
    this.files = files;
    this.folders = folders;
    this.queries = queries;
    this.audit = audit;
    this.cache = cache;
    this.properties = properties;
    this.clock = clock;
  }

  /** The caller's recycle bin, most recently deleted first. Never cached. */
  @Transactional(readOnly = true)
  public TrashResponse list(UUID ownerId, TrashType type, PageRequest page) {
    String scope = SCOPE_PREFIX + type.name();
    PageCursor cursor = page.cursor();
    if (cursor != null) {
      cursor.requireMatching(scope, SortField.DELETED_AT, SortOrder.DESC);
    }
    int limit = page.limit();
    List<TrashRow> rows = trash.list(
        ownerId, type != TrashType.FILE, type != TrashType.FOLDER, cursor, limit + 1);
    boolean more = rows.size() > limit;
    List<TrashRow> pageRows = rows.subList(0, Math.min(rows.size(), limit));
    List<TrashItemDto> items = pageRows.stream()
        .map(row -> TrashItemDto.of(row, properties.retention().trashTtl()))
        .toList();
    String nextCursor = null;
    if (more) {
      TrashRow last = pageRows.get(pageRows.size() - 1);
      nextCursor = new PageCursor(
          scope, SortField.DELETED_AT, SortOrder.DESC, 0, last.id(), last.deletedAt().toString())
          .encode();
    }
    return new TrashResponse(items, nextCursor);
  }

  /**
   * Brings a file back. A file that is not in the caller's bin — never existed, belongs to
   * somebody else, or was never deleted — is reported as "not found", like everywhere else.
   */
  @Transactional
  public FileDto restoreFile(UUID ownerId, UUID fileId) {
    queries.lockOwnerTree(ownerId);
    TrashRow row = trash.findDeleted(ownerId, false, fileId)
        .orElseThrow(() -> ApiException.notFound("File not found."));
    requireLiveContainer(ownerId, row);
    trash.restoreFile(ownerId, fileId, now());
    audit.record(
        ownerId,
        AuditAction.FILE_RESTORED,
        AuditResourceType.FILE,
        fileId,
        AuditService.metadata("name", row.name(), "folderId", row.containerId()));
    cache.evictOwnerAfterCommit(ownerId);
    return FileDto.of(files.findByIdAndOwnerId(fileId, ownerId)
        .orElseThrow(() -> ApiException.notFound("File not found.")));
  }

  /**
   * Brings a folder and everything below it back.
   *
   * <p>The folder itself has to fit where it was: a live sibling that has taken its name makes the
   * restore fail with {@code folder.name.duplicate}, exactly like a rename would. Inside the
   * subtree two folders can only collide when both were deleted one after the other with the same
   * name; the first one restored wins and the other stays in the bin, where it can be restored on
   * its own once the first has been renamed.
   */
  @Transactional
  public FolderDto restoreFolder(UUID ownerId, UUID folderId) {
    queries.lockOwnerTree(ownerId);
    TrashRow root = trash.findDeleted(ownerId, true, folderId)
        .orElseThrow(() -> ApiException.notFound("Folder not found."));
    requireLiveContainer(ownerId, root);
    if (trash.liveSiblingHasName(
        ownerId, root.containerId(), Names.normalized(root.name()), folderId)) {
      throw ApiException.conflict(
          "folder.name.duplicate",
          "A folder with this name already exists in the destination folder.");
    }

    Instant now = now();
    int restoredFolders = 0;
    int restoredFiles = 0;
    Set<UUID> leftBehind = new HashSet<>();
    for (SubtreeFolder folder : trash.subtreeFolders(ownerId, folderId)) {
      if (leftBehind.contains(folder.parentId())
          || trash.liveSiblingHasName(
              ownerId, folder.parentId(), folder.normalizedName(), folder.id())) {
        leftBehind.add(folder.id());
        continue;
      }
      restoredFolders += trash.restoreFolder(ownerId, folder.id(), now);
      restoredFiles += trash.restoreFilesInFolder(ownerId, folder.id(), now);
    }
    audit.record(
        ownerId,
        AuditAction.FOLDER_RESTORED,
        AuditResourceType.FOLDER,
        folderId,
        AuditService.metadata(
            "name", root.name(),
            "parentId", root.containerId(),
            "folders", restoredFolders,
            "files", restoredFiles,
            "leftBehind", leftBehind.size()));
    cache.evictOwnerAfterCommit(ownerId);
    return FolderDto.of(folders.findByIdAndOwnerId(folderId, ownerId)
        .orElseThrow(() -> ApiException.notFound("Folder not found.")));
  }

  /** An item whose containing folder is in the bin cannot be restored on its own. */
  private void requireLiveContainer(UUID ownerId, TrashRow row) {
    if (row.containerId() != null && trash.isFolderDeleted(ownerId, row.containerId())) {
      throw ApiException.conflict(
          "restore.parent_deleted",
          "The folder that contains this item is in the recycle bin. Restore it first.");
    }
  }

  /** PostgreSQL stores microseconds; truncate so responses match what was persisted. */
  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS);
  }
}
