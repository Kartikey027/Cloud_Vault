package com.cloudvault.sharing.dto;

import com.cloudvault.sharing.domain.Share;
import java.time.Instant;
import java.util.UUID;

/** A share as its creator sees it. A link's token is never part of this DTO. */
public record ShareDto(
    UUID id,
    String resourceType,
    UUID resourceId,
    String resourceName,
    String kind,
    String recipientEmail,
    String permission,
    Instant createdAt,
    Instant expiresAt,
    Instant revokedAt) {

  public static final String KIND_USER = "USER";
  public static final String KIND_LINK = "LINK";

  public static ShareDto of(Share share, String resourceName) {
    return new ShareDto(
        share.getId(),
        share.getResourceType().name(),
        share.getResourceId(),
        resourceName,
        share.isLink() ? KIND_LINK : KIND_USER,
        share.getRecipientEmail(),
        share.getPermission().name(),
        share.getCreatedAt(),
        share.getExpiresAt(),
        share.getRevokedAt());
  }
}
