package com.cloudvault.upload.dto;

import com.cloudvault.upload.domain.UploadSession;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Everything a client needs to start, resume or finish an upload: the chunk strategy, the parts the
 * store already holds, and the reservation's expiry. Object keys and storage upload ids are
 * deliberately absent; they are opaque and never leave the server.
 *
 * <p>{@code lastActivityAt} and {@code progressBytes} are ephemeral hints from Redis (Phase 6);
 * they are absent or zero when no hint is available. {@code parts} is authoritative.
 */
public record UploadSessionDto(
    UUID id,
    UUID folderId,
    UUID targetFileId,
    String fileName,
    String state,
    long size,
    int chunkSize,
    int partCount,
    String checksumSha256,
    String contentType,
    Instant createdAt,
    Instant expiresAt,
    UUID fileId,
    List<UploadPartDto> parts,
    Instant lastActivityAt,
    long progressBytes) {

  public static UploadSessionDto of(UploadSession session, List<UploadPartDto> parts) {
    return of(session, parts, null, 0L);
  }

  public static UploadSessionDto of(
      UploadSession session, List<UploadPartDto> parts, Instant lastActivityAt, long progressBytes) {
    return new UploadSessionDto(
        session.getId(),
        session.getTargetFolderId(),
        session.getTargetFileId(),
        session.getIntendedName(),
        session.getState().name(),
        session.getTotalSize(),
        session.getChunkSize(),
        session.getPartCount(),
        session.getExpectedChecksum(),
        session.getContentType(),
        session.getCreatedAt(),
        session.getExpiresAt(),
        session.getFileId(),
        parts,
        lastActivityAt,
        progressBytes);
  }
}
