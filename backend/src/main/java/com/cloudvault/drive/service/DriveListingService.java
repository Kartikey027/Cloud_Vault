package com.cloudvault.drive.service;

import com.cloudvault.cache.CacheKeys;
import com.cloudvault.cache.MetadataCache;
import com.cloudvault.common.ApiException;
import com.cloudvault.common.Hashes;
import com.cloudvault.common.PageCursor;
import com.cloudvault.common.PageRequest;
import com.cloudvault.common.SortField;
import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.drive.domain.Folder;
import com.cloudvault.drive.dto.DriveItemDto;
import com.cloudvault.drive.dto.FolderChildrenResponse;
import com.cloudvault.drive.dto.FolderDto;
import com.cloudvault.drive.dto.ItemPageResponse;
import com.cloudvault.drive.repository.DriveQueryRepository;
import com.cloudvault.drive.repository.DriveQueryRepository.DriveRow;
import com.cloudvault.drive.repository.DriveQueryRepository.Target;
import com.cloudvault.drive.repository.FolderRepository;
import com.cloudvault.sharing.service.ShareAccessService;
import java.text.Normalizer;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Keyset-paginated listings and search (ADR-003). The stream is folders first, then files; a cursor
 * says which part it continues. No OFFSET is used, so pages stay stable while rows are inserted or
 * deleted.
 */
@Service
public class DriveListingService {

  private static final String ROOT_SCOPE = "children:root";
  private static final int FOLDER_RANK = 0;
  private static final int FILE_RANK = 1;

  private final DriveQueryRepository queries;
  private final FolderService folderService;
  private final FolderRepository folders;
  private final ShareAccessService access;
  private final CloudVaultProperties properties;
  private final MetadataCache cache;
  private final Clock clock;

  public DriveListingService(
      DriveQueryRepository queries,
      FolderService folderService,
      FolderRepository folders,
      ShareAccessService access,
      CloudVaultProperties properties,
      MetadataCache cache,
      Clock clock) {
    this.queries = queries;
    this.folderService = folderService;
    this.folders = folders;
    this.access = access;
    this.properties = properties;
    this.cache = cache;
    this.clock = clock;
  }

  /**
   * Lists a folder for a caller. The caller's own folders go through the cache. A folder that was
   * shared with the caller is authorised and read from PostgreSQL on every request, so a revoked
   * share stops working at once (ADR-009). A folder the caller may not see is reported exactly
   * like one that does not exist.
   *
   * @param folderId {@code null} lists the caller's own drive root
   */
  @Transactional(readOnly = true)
  public FolderChildrenResponse listChildren(
      UUID callerId, String callerEmail, UUID folderId, PageRequest page) {
    if (folderId == null) {
      return listOwnChildren(callerId, null, ROOT_SCOPE, page);
    }
    Folder folder = folders.findById(folderId)
        .orElseThrow(() -> ApiException.notFound("Folder not found."));
    if (!folder.getOwnerId().equals(callerId)) {
      if (access.permissionOnFolder(callerEmail, folderId).isEmpty()) {
        throw ApiException.notFound("Folder not found.");
      }
      return loadChildren(folder.getOwnerId(), folderId, "children:" + folderId, page);
    }
    return listOwnChildren(callerId, folderId, "children:" + folderId, page);
  }

  /**
   * Lists a folder's contents for its owner. The caller has already authorised access (a link
   * token was resolved), so no ownership check happens here.
   */
  @Transactional(readOnly = true)
  public FolderChildrenResponse listChildrenOf(UUID ownerId, UUID folderId, PageRequest page) {
    return loadChildren(ownerId, folderId, "children:" + folderId, page);
  }

  private FolderChildrenResponse listOwnChildren(
      UUID ownerId, UUID folderId, String scope, PageRequest page) {
    if (!properties.cache().enabled()) {
      return loadChildren(ownerId, folderId, scope, page);
    }
    // Cache-aside: the generation is read before the query, so a page is never stored under a
    // generation that a concurrent commit has already superseded.
    String key = CacheKeys.listing(ownerId, cache.generation(ownerId), scope, page);
    Optional<FolderChildrenResponse> cached = cache.get(key, FolderChildrenResponse.class);
    if (cached.isPresent()) {
      return cached.get();
    }
    FolderChildrenResponse response = loadChildren(ownerId, folderId, scope, page);
    cache.put(key, response, properties.cache().listingTtl());
    return response;
  }

  /**
   * Searches the caller's own drive and everything currently shared with them. The result is
   * never cached: it depends on shares other users control, and a revocation must take effect on
   * the next request (ADR-009).
   */
  @Transactional(readOnly = true)
  public ItemPageResponse search(
      UUID callerId, String callerEmail, String rawQuery, SearchType type, PageRequest page) {
    String query = normalizeQuery(rawQuery);
    // The cursor is bound to the query text without carrying it around.
    String scope = "search:" + type + ":" + Hashes.sha256Hex(query).substring(0, 16);
    Page result = fetch(
        callerId,
        callerEmail,
        type != SearchType.FILE,
        type != SearchType.FOLDER,
        Target.search(likePattern(query)),
        scope,
        page);
    return new ItemPageResponse(result.items(), result.nextCursor());
  }

  private FolderChildrenResponse loadChildren(
      UUID ownerId, UUID folderId, String scope, PageRequest page) {
    FolderDto folder = folderId == null
        ? FolderDto.root()
        : FolderDto.of(folderService.requireFolder(ownerId, folderId));
    Page result = fetch(ownerId, null, true, true, Target.container(folderId), scope, page);
    return new FolderChildrenResponse(folder, result.items(), result.nextCursor());
  }

  private Page fetch(
      UUID ownerId,
      String callerEmail,
      boolean includeFolders,
      boolean includeFiles,
      Target target,
      String scope,
      PageRequest page) {
    PageCursor cursor = page.cursor();
    if (cursor != null) {
      cursor.requireMatching(scope, page.sort(), page.order());
      boolean folderRank = cursor.rank() == FOLDER_RANK && includeFolders;
      boolean fileRank = cursor.rank() == FILE_RANK && includeFiles;
      if (!folderRank && !fileRank) {
        throw PageCursor.invalidCursor();
      }
    }

    int limit = page.limit();
    List<DriveItemDto> items = new ArrayList<>(limit + 1);
    List<DriveRow> folderRows = List.of();

    if (includeFolders && (cursor == null || cursor.rank() == FOLDER_RANK)) {
      folderRows = rows(ownerId, callerEmail, true, target, page, cursor, limit + 1);
      if (folderRows.size() > limit) {
        append(items, folderRows, limit);
        return new Page(items, encode(scope, page, FOLDER_RANK, folderRows.get(limit - 1)));
      }
      append(items, folderRows, folderRows.size());
    }

    if (includeFiles) {
      PageCursor fileCursor = cursor != null && cursor.rank() == FILE_RANK ? cursor : null;
      int remaining = limit - items.size();
      if (remaining > 0) {
        List<DriveRow> fileRows =
            rows(ownerId, callerEmail, false, target, page, fileCursor, remaining + 1);
        if (fileRows.size() > remaining) {
          append(items, fileRows, remaining);
          return new Page(items, encode(scope, page, FILE_RANK, fileRows.get(remaining - 1)));
        }
        append(items, fileRows, fileRows.size());
      } else if (!rows(ownerId, callerEmail, false, target, page, fileCursor, 1).isEmpty()) {
        // The page is full of folders and at least one file follows: continue after the last folder.
        return new Page(items, encode(scope, page, FOLDER_RANK, folderRows.get(limit - 1)));
      }
    }
    return new Page(items, null);
  }

  /**
   * One part of the stream. A container listing is the owner's own data; a search also covers
   * what is shared with the caller, evaluated now.
   */
  private List<DriveRow> rows(
      UUID ownerId,
      String callerEmail,
      boolean folders,
      Target target,
      PageRequest page,
      PageCursor cursor,
      int limit) {
    if (target.search()) {
      return queries.listAccessible(ownerId, callerEmail, folders, target.searchPattern(),
          page.sort(), page.order(), cursor, limit, clock.instant());
    }
    return queries.list(ownerId, folders, target, page.sort(), page.order(), cursor, limit);
  }

  private static void append(List<DriveItemDto> items, List<DriveRow> rows, int count) {
    for (int index = 0; index < count; index++) {
      items.add(DriveItemDto.of(rows.get(index)));
    }
  }

  private static String encode(String scope, PageRequest page, int rank, DriveRow row) {
    String key = page.sort() == SortField.NAME ? row.normalizedName() : row.createdAt().toString();
    return new PageCursor(scope, page.sort(), page.order(), rank, row.id(), key).encode();
  }

  private String normalizeQuery(String raw) {
    if (raw == null) {
      throw ApiException.validation("q", "Search query is required.");
    }
    String query = Normalizer.normalize(raw.trim(), Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    if (query.isEmpty()) {
      throw ApiException.validation("q", "Search query must not be blank.");
    }
    if (query.length() > properties.drive().maxSearchLength()) {
      throw ApiException.validation(
          "q",
          "Search query must be at most " + properties.drive().maxSearchLength() + " characters.");
    }
    return query;
  }

  /** A substring match where the user's {@code %} and {@code _} are literal, not wildcards. */
  private static String likePattern(String query) {
    String literal = query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    return "%" + literal + "%";
  }

  private record Page(List<DriveItemDto> items, String nextCursor) {}
}
