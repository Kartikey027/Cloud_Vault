package com.cloudvault.drive.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.SQLRestriction;

/**
 * File metadata. {@code folderId == null} means the owner's drive root (ADR-002). The binary object
 * and its versions arrive with the upload pipeline in Phase 5.
 */
@Entity
@Table(name = "files")
@SQLRestriction("deleted_at IS NULL")
public class File {

  @Id
  @Column(name = "id", nullable = false, updatable = false)
  private UUID id;

  @Column(name = "owner_id", nullable = false, updatable = false)
  private UUID ownerId;

  @Column(name = "folder_id")
  private UUID folderId;

  @Column(name = "display_name", nullable = false, length = 255)
  private String displayName;

  @Column(name = "normalized_name", nullable = false, length = 255)
  private String normalizedName;

  @Column(name = "current_version_id")
  private UUID currentVersionId;

  @Enumerated(EnumType.STRING)
  @Column(name = "state", nullable = false, length = 32)
  private FileState state;

  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  @Column(name = "deleted_at")
  private Instant deletedAt;

  protected File() {
    // JPA
  }

  public File(
      UUID id,
      UUID ownerId,
      UUID folderId,
      String displayName,
      String normalizedName,
      FileState state,
      Instant now) {
    this.id = id;
    this.ownerId = ownerId;
    this.folderId = folderId;
    this.displayName = displayName;
    this.normalizedName = normalizedName;
    this.state = state;
    this.createdAt = now;
    this.updatedAt = now;
  }

  public UUID getId() {
    return id;
  }

  public UUID getOwnerId() {
    return ownerId;
  }

  public UUID getFolderId() {
    return folderId;
  }

  public String getDisplayName() {
    return displayName;
  }

  public String getNormalizedName() {
    return normalizedName;
  }

  public UUID getCurrentVersionId() {
    return currentVersionId;
  }

  public FileState getState() {
    return state;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }

  public Instant getDeletedAt() {
    return deletedAt;
  }

  /** Points the file at its current version. Only the upload pipeline calls this. */
  public void attachVersion(UUID versionId, Instant now) {
    this.currentVersionId = versionId;
    this.updatedAt = now;
  }

  public void rename(String displayName, String normalizedName, Instant now) {
    this.displayName = displayName;
    this.normalizedName = normalizedName;
    this.updatedAt = now;
  }

  public void moveTo(UUID folderId, Instant now) {
    this.folderId = folderId;
    this.updatedAt = now;
  }

  public void softDelete(Instant now) {
    this.deletedAt = now;
    this.updatedAt = now;
  }
}
