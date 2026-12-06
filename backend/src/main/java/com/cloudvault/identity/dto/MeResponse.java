package com.cloudvault.identity.dto;

import com.cloudvault.identity.domain.QuotaAccount;
import com.cloudvault.identity.domain.User;
import java.time.Instant;
import java.util.UUID;

/** The current user's profile and quota. */
public record MeResponse(
    UUID id,
    String email,
    String displayName,
    String status,
    Instant createdAt,
    QuotaDto quota) {

  public static MeResponse of(User user, QuotaAccount quota) {
    return new MeResponse(
        user.getId(),
        user.getEmail(),
        user.getDisplayName(),
        user.getStatus().name(),
        user.getCreatedAt(),
        QuotaDto.of(quota));
  }
}
