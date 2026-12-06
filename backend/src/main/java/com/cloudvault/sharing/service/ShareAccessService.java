package com.cloudvault.sharing.service;

import com.cloudvault.sharing.domain.SharePermission;
import com.cloudvault.sharing.repository.ShareQueryRepository;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Answers "may this user do that with this item because it was shared with them?". The drive
 * services ask on every request; nothing is remembered between requests.
 *
 * <p>This is the only part of sharing the drive module depends on, and it has no dependency on the
 * drive module's services, so the two packages do not form a bean cycle.
 */
@Service
public class ShareAccessService {

  private final ShareQueryRepository queries;
  private final Clock clock;

  public ShareAccessService(ShareQueryRepository queries, Clock clock) {
    this.queries = queries;
    this.clock = clock;
  }

  /** The strongest permission a user holds on a file, directly or through a folder above it. */
  @Transactional(readOnly = true)
  public Optional<SharePermission> permissionOnFile(String email, UUID fileId) {
    return queries.permissionOnFile(email, fileId, clock.instant());
  }

  /** The strongest permission a user holds on a folder, directly or through a folder above it. */
  @Transactional(readOnly = true)
  public Optional<SharePermission> permissionOnFolder(String email, UUID folderId) {
    return queries.permissionOnFolder(email, folderId, clock.instant());
  }
}
