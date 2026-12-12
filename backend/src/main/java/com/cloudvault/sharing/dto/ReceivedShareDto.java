package com.cloudvault.sharing.dto;

import com.cloudvault.sharing.repository.ShareQueryRepository.ReceivedShare;
import java.time.Instant;
import java.util.UUID;

/** One entry of the "shared with me" listing. */
public record ReceivedShareDto(
    UUID shareId,
    String resourceType,
    UUID resourceId,
    String name,
    String permission,
    Instant sharedAt,
    Instant expiresAt,
    String ownerDisplayName) {

  public static ReceivedShareDto of(ReceivedShare row) {
    return new ReceivedShareDto(
        row.shareId(),
        row.resourceType(),
        row.resourceId(),
        row.resourceName(),
        row.permission().name(),
        row.sharedAt(),
        row.expiresAt(),
        row.ownerDisplayName());
  }
}
