package com.cloudvault.upload.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.UUID;

/**
 * Starts an upload. {@code folderId} omitted or null targets the drive root. {@code chunkSize} is
 * optional; when given it must be between the configured minimum and maximum. {@code checksumSha256}
 * is the SHA-256 of the whole file; when given, completion verifies the assembled object against it.
 *
 * <p>{@code fileId} uploads a new version of a file that already exists (Phase 8). It must then be
 * the only target: {@code folderId} has to be omitted, and {@code fileName} is optional and
 * ignored, because a new version neither renames nor moves the file.
 */
public record CreateUploadRequest(
    String fileName,
    UUID folderId,
    UUID fileId,
    @NotNull(message = "Size is required.") @Positive(message = "Size must be a positive number of bytes.") Long size,
    @Positive(message = "Chunk size must be a positive number of bytes.") Long chunkSize,
    String checksumSha256,
    String contentType) {}
