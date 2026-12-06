package com.cloudvault.drive.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;

/** {@code parentId} omitted or null creates the folder in the drive root. */
public record CreateFolderRequest(
    @NotBlank(message = "Name is required.") @Size(max = 255, message = "Name must be at most 255 characters.") String name,
    UUID parentId) {}
