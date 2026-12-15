package com.cloudvault.sharing.service;

import com.cloudvault.audit.AuditAction;
import com.cloudvault.audit.AuditResourceType;
import com.cloudvault.audit.AuditService;
import com.cloudvault.common.ApiException;
import com.cloudvault.common.Emails;
import com.cloudvault.common.PageCursor;
import com.cloudvault.common.PageRequest;
import com.cloudvault.common.SortField;
import com.cloudvault.common.SortOrder;
import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.drive.domain.File;
import com.cloudvault.drive.domain.Folder;
import com.cloudvault.drive.dto.DownloadDto;
import com.cloudvault.drive.dto.FolderChildrenResponse;
import com.cloudvault.drive.repository.FileRepository;
import com.cloudvault.drive.repository.FolderRepository;
import com.cloudvault.drive.service.DriveListingService;
import com.cloudvault.drive.service.FileDownloadService;
import com.cloudvault.identity.domain.User;
import com.cloudvault.identity.repository.UserRepository;
import com.cloudvault.identity.security.AuthenticatedUser;
import com.cloudvault.metrics.CloudVaultMetrics;
import com.cloudvault.sharing.domain.Share;
import com.cloudvault.sharing.domain.SharePermission;
import com.cloudvault.sharing.domain.ShareResourceType;
import com.cloudvault.sharing.dto.CreateShareRequest;
import com.cloudvault.sharing.dto.CreateShareResponse;
import com.cloudvault.sharing.dto.ReceivedShareDto;
import com.cloudvault.sharing.dto.ShareDto;
import com.cloudvault.sharing.dto.SharedResourceDto;
import com.cloudvault.sharing.dto.SharedWithMeResponse;
import com.cloudvault.sharing.repository.ShareQueryRepository;
import com.cloudvault.sharing.repository.ShareRepository;
import com.cloudvault.versions.domain.FileVersion;
import com.cloudvault.versions.repository.FileVersionRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creating, listing and revoking shares, and resolving link tokens.
 *
 * <p>Only the owner of an item can share it or revoke a share on it. A link token is a bearer
 * capability: whoever holds it gets exactly the permission it was created with, and nothing else.
 * Unknown, revoked, expired and deleted-resource links all fail the same way, so a token cannot be
 * probed for existence (ADR-009).
 */
@Service
public class ShareService {

  static final String RECEIVED_SCOPE = "shares:received";

  private final ShareRepository shares;
  private final ShareQueryRepository queries;
  private final FolderRepository folders;
  private final FileRepository files;
  private final FileVersionRepository versions;
  private final UserRepository users;
  private final AuditService audit;
  private final CloudVaultProperties properties;
  private final DriveListingService listingService;
  private final FileDownloadService downloadService;
  private final Clock clock;
  private final CloudVaultMetrics metrics;

  public ShareService(
      ShareRepository shares,
      ShareQueryRepository queries,
      FolderRepository folders,
      FileRepository files,
      FileVersionRepository versions,
      UserRepository users,
      AuditService audit,
      CloudVaultProperties properties,
      DriveListingService listingService,
      FileDownloadService downloadService,
      Clock clock,
      CloudVaultMetrics metrics) {
    this.shares = shares;
    this.queries = queries;
    this.folders = folders;
    this.files = files;
    this.versions = versions;
    this.users = users;
    this.audit = audit;
    this.properties = properties;
    this.listingService = listingService;
    this.downloadService = downloadService;
    this.clock = clock;
    this.metrics = metrics;
  }

  @Transactional
  public CreateShareResponse create(AuthenticatedUser creator, CreateShareRequest request) {
    Instant now = now();
    String resourceName =
        requireOwnedResource(creator.id(), request.resourceType(), request.resourceId());
    boolean link = request.recipientEmail() == null;
    Instant expiresAt = resolveExpiry(request.expiresAt(), now, link);

    String recipientEmail = null;
    String token = null;
    if (link) {
      token = ShareTokens.generate();
    } else {
      recipientEmail = normalizeRecipient(request.recipientEmail());
      if (recipientEmail.equals(creator.email())) {
        throw ApiException.validation(
            "recipientEmail", "An item cannot be shared with yourself.");
      }
      Share existing = shares
          .findByResourceTypeAndResourceIdAndRecipientEmailAndRevokedAtIsNull(
              request.resourceType(), request.resourceId(), recipientEmail)
          .orElse(null);
      if (existing != null) {
        if (existing.isActiveAt(now)) {
          throw ApiException.conflict(
              "share.already_exists", "This item is already shared with that user.");
        }
        // Expired but never revoked: retire the row so the new share can take its place. The
        // update is flushed first, because Hibernate would otherwise insert before updating and
        // the partial unique index would still see the old row as live.
        existing.revoke(now);
        shares.flush();
      }
    }

    Share share = new Share(
        UUID.randomUUID(),
        request.resourceType(),
        request.resourceId(),
        creator.id(),
        recipientEmail,
        link ? ShareTokens.hash(token) : null,
        request.permission(),
        now,
        expiresAt);
    shares.saveAndFlush(share);
    audit.record(
        creator.id(),
        AuditAction.SHARE_CREATED,
        AuditResourceType.SHARE,
        share.getId(),
        AuditService.metadata(
            "resourceType", request.resourceType().name(),
            "resourceId", request.resourceId(),
            "kind", link ? ShareDto.KIND_LINK : ShareDto.KIND_USER,
            "recipientEmail", recipientEmail,
            "permission", request.permission().name(),
            "expiresAt", expiresAt));
    metrics.shareCreated();
    return new CreateShareResponse(ShareDto.of(share, resourceName), token);
  }

  /** Revokes a share the caller created. Revoking twice is not an error and is audited once. */
  @Transactional
  public void revoke(UUID creatorId, UUID shareId) {
    Share share = shares.findByIdAndCreatorId(shareId, creatorId)
        .orElseThrow(() -> ApiException.notFound("Share not found."));
    if (share.isRevoked()) {
      return;
    }
    share.revoke(now());
    audit.record(
        creatorId,
        AuditAction.SHARE_REVOKED,
        AuditResourceType.SHARE,
        shareId,
        AuditService.metadata(
            "resourceType", share.getResourceType().name(),
            "resourceId", share.getResourceId()));
    metrics.shareRevoked();
  }

  /** Every share the caller created for one item, newest first. Only the item's owner may ask. */
  @Transactional(readOnly = true)
  public List<ShareDto> listOwn(UUID creatorId, ShareResourceType type, UUID resourceId) {
    String resourceName = requireOwnedResource(creatorId, type, resourceId);
    return shares
        .findByResourceTypeAndResourceIdAndCreatorIdOrderByCreatedAtDesc(type, resourceId, creatorId)
        .stream()
        .map(share -> ShareDto.of(share, resourceName))
        .toList();
  }

  /** Active shares addressed to the caller's e-mail address, newest first. */
  @Transactional(readOnly = true)
  public SharedWithMeResponse received(String recipientEmail, PageRequest page) {
    PageCursor cursor = page.cursor();
    if (cursor != null) {
      cursor.requireMatching(RECEIVED_SCOPE, SortField.CREATED_AT, SortOrder.DESC);
    }
    List<ReceivedShareDto> rows = queries
        .received(recipientEmail, clock.instant(), cursor, page.limit() + 1)
        .stream()
        .map(ReceivedShareDto::of)
        .toList();
    String nextCursor = null;
    if (rows.size() > page.limit()) {
      ReceivedShareDto last = rows.get(page.limit() - 1);
      nextCursor = new PageCursor(
          RECEIVED_SCOPE, SortField.CREATED_AT, SortOrder.DESC, 0, last.shareId(),
          last.sharedAt().toString()).encode();
    }
    return new SharedWithMeResponse(rows.subList(0, Math.min(rows.size(), page.limit())), nextCursor);
  }

  /** Resolves a link token to the item it shares. Fails closed for anything that is not active. */
  @Transactional(readOnly = true)
  public SharedResourceDto resolve(String token) {
    return describe(requireActiveLink(token));
  }

  /** Lists a folder reached through a link. Only a folder link has children. */
  @Transactional(readOnly = true)
  public FolderChildrenResponse linkChildren(String token, PageRequest page) {
    Share share = requireActiveLink(token);
    if (share.getResourceType() != ShareResourceType.FOLDER) {
      throw linkNotFound();
    }
    Folder folder = folders.findById(share.getResourceId())
        .orElseThrow(ShareService::linkNotFound);
    return listingService.listChildrenOf(folder.getOwnerId(), folder.getId(), page);
  }

  /**
   * Issues a download URL for a file reached through a link: the linked file itself
   * ({@code fileId == null}) or a file inside the linked folder.
   */
  @Transactional(readOnly = true)
  public DownloadDto linkDownload(String token, UUID fileId) {
    Share share = requireActiveLink(token);
    File file;
    if (share.getResourceType() == ShareResourceType.FILE) {
      if (fileId != null && !fileId.equals(share.getResourceId())) {
        throw linkNotFound();
      }
      file = files.findById(share.getResourceId()).orElseThrow(ShareService::linkNotFound);
    } else {
      if (fileId == null || !queries.fileIsInFolder(share.getResourceId(), fileId)) {
        throw linkNotFound();
      }
      file = files.findById(fileId).orElseThrow(ShareService::linkNotFound);
    }
    if (!share.getPermission().includes(SharePermission.DOWNLOAD)) {
      throw ApiException.forbidden(
          "share.download_not_allowed", "This link does not allow downloads.");
    }
    return downloadService.issueFor(file);
  }

  private Share requireActiveLink(String token) {
    if (!ShareTokens.isWellFormed(token)) {
      throw linkNotFound();
    }
    Share share = shares.findByTokenHash(ShareTokens.hash(token))
        .orElseThrow(ShareService::linkNotFound);
    if (!share.isActiveAt(clock.instant())) {
      throw linkNotFound();
    }
    return share;
  }

  private SharedResourceDto describe(Share share) {
    User owner = users.findById(share.getCreatorId()).orElseThrow(ShareService::linkNotFound);
    if (share.getResourceType() == ShareResourceType.FILE) {
      File file = files.findById(share.getResourceId()).orElseThrow(ShareService::linkNotFound);
      FileVersion version = file.getCurrentVersionId() == null
          ? null
          : versions.findByIdAndFileId(file.getCurrentVersionId(), file.getId()).orElse(null);
      return new SharedResourceDto(
          share.getId(),
          ShareResourceType.FILE.name(),
          file.getId(),
          file.getDisplayName(),
          share.getPermission().name(),
          share.getExpiresAt(),
          owner.getDisplayName(),
          version == null ? null : version.getSizeBytes(),
          version == null ? null : version.getContentType());
    }
    Folder folder = folders.findById(share.getResourceId())
        .orElseThrow(ShareService::linkNotFound);
    return new SharedResourceDto(
        share.getId(),
        ShareResourceType.FOLDER.name(),
        folder.getId(),
        folder.getName(),
        share.getPermission().name(),
        share.getExpiresAt(),
        owner.getDisplayName(),
        null,
        null);
  }

  private String requireOwnedResource(UUID ownerId, ShareResourceType type, UUID resourceId) {
    if (type == ShareResourceType.FILE) {
      return files.findByIdAndOwnerId(resourceId, ownerId)
          .map(File::getDisplayName)
          .orElseThrow(() -> ApiException.notFound("File not found."));
    }
    return folders.findByIdAndOwnerId(resourceId, ownerId)
        .map(Folder::getName)
        .orElseThrow(() -> ApiException.notFound("Folder not found."));
  }

  private Instant resolveExpiry(Instant requested, Instant now, boolean link) {
    Instant expiry = requested != null
        ? requested
        : link ? now.plus(properties.share().defaultLinkTtl()) : null;
    if (expiry == null) {
      return null;
    }
    if (!expiry.isAfter(now)) {
      throw ApiException.validation("expiresAt", "Expiration must be in the future.");
    }
    if (expiry.isAfter(now.plus(properties.share().maxTtl()))) {
      throw ApiException.validation(
          "expiresAt",
          "Expiration must be at most " + properties.share().maxTtl() + " from now.");
    }
    return expiry;
  }

  private static String normalizeRecipient(String raw) {
    try {
      return Emails.normalize(raw);
    } catch (ApiException exception) {
      throw ApiException.validation(
          "recipientEmail", "Recipient must be a valid email address.");
    }
  }

  private static ApiException linkNotFound() {
    return new ApiException(
        HttpStatus.NOT_FOUND,
        "share.not_found",
        "The link is invalid, expired or revoked, or the shared item no longer exists.");
  }

  /** PostgreSQL stores microseconds; truncate so responses match what was persisted. */
  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS);
  }
}
