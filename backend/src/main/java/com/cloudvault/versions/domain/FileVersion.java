package com.cloudvault.versions.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * An immutable version of a file: exactly one object in the store, written once and never
 * modified. A file's current version is a pointer ({@code files.current_version_id}).
 */
@Entity
@Table(name = "file_versions")
public class FileVersion {

  @Id
  @Column(name = "id", nullable = false, updatable = false)
  private UUID id;

  @Column(name = "file_id", nullable = false, updatable = false)
  private UUID fileId;

  @Column(name = "version_number", nullable = false, updatable = false)
  private int versionNumber;

  @Column(name = "object_key", nullable = false, updatable = false, length = 512)
  private String objectKey;

  @Column(name = "size_bytes", nullable = false, updatable = false)
  private long sizeBytes;

  @Column(name = "sha256", updatable = false, length = 64)
  private String sha256;

  @Column(name = "content_type", updatable = false, length = 255)
  private String contentType;

  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  protected FileVersion() {
    // JPA
  }

  public FileVersion(
      UUID id,
      UUID fileId,
      int versionNumber,
      String objectKey,
      long sizeBytes,
      String sha256,
      String contentType,
      Instant now) {
    this.id = id;
    this.fileId = fileId;
    this.versionNumber = versionNumber;
    this.objectKey = objectKey;
    this.sizeBytes = sizeBytes;
    this.sha256 = sha256;
    this.contentType = contentType;
    this.createdAt = now;
  }

  public UUID getId() {
    return id;
  }

  public UUID getFileId() {
    return fileId;
  }

  public int getVersionNumber() {
    return versionNumber;
  }

  public String getObjectKey() {
    return objectKey;
  }

  public long getSizeBytes() {
    return sizeBytes;
  }

  public String getSha256() {
    return sha256;
  }

  public String getContentType() {
    return contentType;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }
}
