package com.cloudvault.drive.service;

import com.cloudvault.cache.CacheKeys;
import com.cloudvault.cache.MetadataCache;
import com.cloudvault.common.ApiException;
import com.cloudvault.common.Hashes;
import com.cloudvault.common.PageCursor;
import com.cloudvault.common.PageRequest;
import com.cloudvault.common.SortField;
import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.drive.dto.DriveItemDto;
import com.cloudvault.drive.dto.FolderChildrenResponse;
import com.cloudvault.drive.dto.FolderDto;
import com.cloudvault.drive.dto.ItemPageResponse;
import com.cloudvault.drive.repository.DriveQueryRepository;
import com.cloudvault.drive.repository.DriveQueryRepository.DriveRow;
import com.cloudvault.drive.repository.DriveQueryRepository.Target;
import java.text.Normalizer;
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
  private final CloudVaultProperties properties;
  private final MetadataCache cache;

  public DriveListingService(
      DriveQueryRepository queries,
      FolderService folderService,
      CloudVaultProperties properties,
      MetadataCache cache) {
    this.queries = queries;
    this.folderService = folderService;
    this.properties = properties;
    this.cache = cache;
  }

  /** @param folderId {@code null} lists the drive root */
  @Transactional(readOnly = true)
  public FolderChildrenResponse listChildren(UUID ownerId, UUID folderId, PageRequest page) {
    String scope = folderId == null ? ROOT_SCOPE : "children:" + folderId;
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

  @Transactional(readOnly = true)
  public ItemPageResponse search(
      UUID ownerId, String rawQuery, SearchType type, PageRequest page) {
    String query = normalizeQuery(rawQuery);
    // The cursor is bound to the query text without carrying it around.
    String scope = "search:" + type + ":" + Hashes.sha256Hex(query).substring(0, 16);
    if (!properties.cache().enabled()) {
      return loadSearch(ownerId, query, type, scope, page);
    }
    String key = CacheKeys.listing(ownerId, cache.generation(ownerId), scope, page);
    Optional<ItemPageResponse> cached = cache.get(key, ItemPageResponse.class);
    if (cached.isPresent()) {
      return cached.get();
    }
    ItemPageResponse response = loadSearch(ownerId, query, type, scope, page);
    cache.put(key, response, properties.cache().listingTtl());
    return response;
  }

  private FolderChildrenResponse loadChildren(
      UUID ownerId, UUID folderId, String scope, PageRequest page) {
    FolderDto folder = folderId == null
        ? FolderDto.root()
        : FolderDto.of(folderService.requireFolder(ownerId, folderId));
    Page result = fetch(ownerId, true, true, Target.container(folderId), scope, page);
    return new FolderChildrenResponse(folder, result.items(), result.nextCursor());
  }

  private ItemPageResponse loadSearch(
      UUID ownerId, String query, SearchType type, String scope, PageRequest page) {
    Page result = fetch(
        ownerId,
        type != SearchType.FILE,
        type != SearchType.FOLDER,
        Target.search(likePattern(query)),
        scope,
        page);
    return new ItemPageResponse(result.items(), result.nextCursor());
  }

  private Page fetch(
      UUID ownerId,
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
      folderRows = queries.list(ownerId, true, target, page.sort(), page.order(), cursor, limit + 1);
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
            queries.list(ownerId, false, target, page.sort(), page.order(), fileCursor, remaining + 1);
        if (fileRows.size() > remaining) {
          append(items, fileRows, remaining);
          return new Page(items, encode(scope, page, FILE_RANK, fileRows.get(remaining - 1)));
        }
        append(items, fileRows, fileRows.size());
      } else if (!queries.list(ownerId, false, target, page.sort(), page.order(), fileCursor, 1)
          .isEmpty()) {
        // The page is full of folders and at least one file follows: continue after the last folder.
        return new Page(items, encode(scope, page, FOLDER_RANK, folderRows.get(limit - 1)));
      }
    }
    return new Page(items, null);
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
