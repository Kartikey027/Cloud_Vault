package com.cloudvault.upload.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** One resumable upload. Quota for {@code totalSize} is reserved for as long as it is ACTIVE. */
@Entity
@Table(name = "upload_sessions")
public class UploadSession {

  @Id
  @Column(name = "id", nullable = false, updatable = false)
  private UUID id;

  @Column(name = "user_id", nullable = false, updatable = false)
  private UUID userId;

  @Column(name = "target_folder_id")
  private UUID targetFolderId;

  /** Set instead of {@code targetFolderId} when the upload adds a version to an existing file. */
  @Column(name = "target_file_id")
  private UUID targetFileId;

  @Column(name = "intended_name", nullable = false, length = 255)
  private String intendedName;

  @Column(name = "normalized_name", nullable = false, length = 255)
  private String normalizedName;

  @Column(name = "total_size", nullable = false)
  private long totalSize;

  @Column(name = "chunk_size", nullable = false)
  private int chunkSize;

  @Column(name = "part_count", nullable = false)
  private int partCount;

  @Column(name = "expected_checksum", length = 64)
  private String expectedChecksum;

  @Column(name = "content_type", nullable = false, length = 255)
  private String contentType;

  @Enumerated(EnumType.STRING)
  @Column(name = "state", nullable = false, length = 32)
  private UploadState state;

  @Column(name = "object_key", nullable = false, length = 512)
  private String objectKey;

  @Column(name = "storage_upload_id", length = 512)
  private String storageUploadId;

  @Column(name = "reservation_bytes", nullable = false)
  private long reservationBytes;

  @Column(name = "file_id")
  private UUID fileId;

  @Column(name = "error_code", length = 64)
  private String errorCode;

  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  @Column(name = "expires_at", nullable = false)
  private Instant expiresAt;

  protected UploadSession() {
    // JPA
  }

  public UploadSession(
      UUID id,
      UUID userId,
      UUID targetFolderId,
      UUID targetFileId,
      String intendedName,
      String normalizedName,
      long totalSize,
      int chunkSize,
      int partCount,
      String expectedChecksum,
      String contentType,
      String objectKey,
      long reservationBytes,
      Instant now,
      Instant expiresAt) {
    this.id = id;
    this.userId = userId;
    this.targetFolderId = targetFolderId;
    this.targetFileId = targetFileId;
    this.intendedName = intendedName;
    this.normalizedName = normalizedName;
    this.totalSize = totalSize;
    this.chunkSize = chunkSize;
    this.partCount = partCount;
    this.expectedChecksum = expectedChecksum;
    this.contentType = contentType;
    this.objectKey = objectKey;
    this.reservationBytes = reservationBytes;
    this.state = UploadState.ACTIVE;
    this.createdAt = now;
    this.updatedAt = now;
    this.expiresAt = expiresAt;
  }

  public UUID getId() {
    return id;
  }

  public UUID getUserId() {
    return userId;
  }

  public UUID getTargetFolderId() {
    return targetFolderId;
  }

  public UUID getTargetFileId() {
    return targetFileId;
  }

  public String getIntendedName() {
    return intendedName;
  }

  public String getNormalizedName() {
    return normalizedName;
  }

  public long getTotalSize() {
    return totalSize;
  }

  public int getChunkSize() {
    return chunkSize;
  }

  public int getPartCount() {
    return partCount;
  }

  public String getExpectedChecksum() {
    return expectedChecksum;
  }

  public String getContentType() {
    return contentType;
  }

  public UploadState getState() {
    return state;
  }

  public String getObjectKey() {
    return objectKey;
  }

  public String getStorageUploadId() {
    return storageUploadId;
  }

  public long getReservationBytes() {
    return reservationBytes;
  }

  public UUID getFileId() {
    return fileId;
  }

  public String getErrorCode() {
    return errorCode;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }

  public Instant getExpiresAt() {
    return expiresAt;
  }

  public boolean isExpiredAt(Instant now) {
    return !expiresAt.isAfter(now);
  }

  /** Every part but the last is exactly {@code chunkSize} bytes; the last holds the remainder. */
  public long expectedPartSize(int partNumber) {
    return partNumber < partCount
        ? chunkSize
        : totalSize - (long) chunkSize * (partCount - 1);
  }

  public void attachStorageUpload(String storageUploadId, Instant now) {
    this.storageUploadId = storageUploadId;
    this.updatedAt = now;
  }

  /**
   * The object has been assembled in the store. The storage upload id is kept until the session
   * reaches a terminal state, so a retry after a crash can still ask the store what happened.
   */
  public void markFinalizing(Instant now) {
    this.state = UploadState.FINALIZING;
    this.updatedAt = now;
  }

  public void markCompleted(UUID fileId, Instant now) {
    this.state = UploadState.COMPLETED;
    this.fileId = fileId;
    this.storageUploadId = null;
    this.updatedAt = now;
  }

  public void markAborted(Instant now) {
    this.state = UploadState.ABORTED;
    this.storageUploadId = null;
    this.updatedAt = now;
  }

  public void markExpired(Instant now) {
    this.state = UploadState.EXPIRED;
    this.storageUploadId = null;
    this.updatedAt = now;
  }

  public void markFailed(String errorCode, Instant now) {
    this.state = UploadState.FAILED;
    this.errorCode = errorCode;
    this.storageUploadId = null;
    this.updatedAt = now;
  }
}
