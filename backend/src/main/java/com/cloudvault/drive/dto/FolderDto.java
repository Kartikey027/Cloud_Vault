package com.cloudvault.drive.dto;

import com.cloudvault.drive.domain.Folder;
import java.time.Instant;
import java.util.UUID;

public record FolderDto(
    UUID id, UUID parentId, String name, Instant createdAt, Instant updatedAt) {

  public static final String ROOT_NAME = "My Drive";

  public static FolderDto of(Folder folder) {
    return new FolderDto(
        folder.getId(),
        folder.getParentId(),
        folder.getName(),
        folder.getCreatedAt(),
        folder.getUpdatedAt());
  }

  /** The virtual root: it has no id and no timestamps (ADR-002). */
  public static FolderDto root() {
    return new FolderDto(null, null, ROOT_NAME, null, null);
  }
}
