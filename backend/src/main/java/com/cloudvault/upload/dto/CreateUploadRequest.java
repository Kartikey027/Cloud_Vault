package com.cloudvault.upload.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.UUID;

/**
 * Starts an upload. {@code folderId} omitted or null targets the drive root. {@code chunkSize} is
 * optional; when given it must be between the configured minimum and maximum. {@code checksumSha256}
 * is the SHA-256 of the whole file; when given, completion verifies the assembled object against it.
 */
public record CreateUploadRequest(
    @NotBlank(message = "File name is required.") String fileName,
    UUID folderId,
    @NotNull(message = "Size is required.") @Positive(message = "Size must be a positive number of bytes.") Long size,
    @Positive(message = "Chunk size must be a positive number of bytes.") Long chunkSize,
    String checksumSha256,
    String contentType) {}
