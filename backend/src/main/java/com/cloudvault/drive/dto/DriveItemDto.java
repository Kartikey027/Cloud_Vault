package com.cloudvault.drive.dto;

import com.cloudvault.drive.repository.DriveQueryRepository.DriveRow;

/**
 * One entry of a listing or search result. Exactly one of {@code folder} / {@code file} is set and
 * {@code type} says which, so the client can branch without guessing.
 */
public record DriveItemDto(String type, FolderDto folder, FileDto file) {

  public static final String FOLDER = "FOLDER";
  public static final String FILE = "FILE";

  public static DriveItemDto of(DriveRow row) {
    if (row.folder()) {
      return new DriveItemDto(
          FOLDER,
          new FolderDto(row.id(), row.containerId(), row.name(), row.createdAt(), row.updatedAt()),
          null);
    }
    return new DriveItemDto(
        FILE,
        null,
        new FileDto(
            row.id(),
            row.containerId(),
            row.name(),
            row.state(),
            row.currentVersionId(),
            row.createdAt(),
            row.updatedAt()));
  }
}
