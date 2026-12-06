package com.cloudvault.drive.dto;

import com.cloudvault.drive.domain.File;
import java.time.Instant;
import java.util.UUID;

public record FileDto(
    UUID id,
    UUID folderId,
    String displayName,
    String state,
    UUID currentVersionId,
    Instant createdAt,
    Instant updatedAt) {

  public static FileDto of(File file) {
    return new FileDto(
        file.getId(),
        file.getFolderId(),
        file.getDisplayName(),
        file.getState().name(),
        file.getCurrentVersionId(),
        file.getCreatedAt(),
        file.getUpdatedAt());
  }
}
