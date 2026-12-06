package com.cloudvault.drive.dto;

import com.cloudvault.drive.repository.TrashQueryRepository.TrashRow;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * One entry of the recycle bin. {@code purgeAt} is when the retention window ends and the item is
 * removed for good.
 */
public record TrashItemDto(
    String type, UUID id, String name, UUID parentId, Instant deletedAt, Instant purgeAt) {

  public static TrashItemDto of(TrashRow row, Duration trashTtl) {
    return new TrashItemDto(
        row.folder() ? "FOLDER" : "FILE",
        row.id(),
        row.name(),
        row.containerId(),
        row.deletedAt(),
        row.deletedAt().plus(trashTtl));
  }
}
