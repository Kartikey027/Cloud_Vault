package com.cloudvault.drive.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.SQLRestriction;

/** A folder. {@code parentId == null} means the owner's drive root (ADR-002). */
@Entity
@Table(name = "folders")
@SQLRestriction("deleted_at IS NULL")
public class Folder {

  @Id
  @Column(name = "id", nullable = false, updatable = false)
  private UUID id;

  @Column(name = "owner_id", nullable = false, updatable = false)
  private UUID ownerId;

  @Column(name = "parent_id")
  private UUID parentId;

  @Column(name = "name", nullable = false, length = 255)
  private String name;

  @Column(name = "normalized_name", nullable = false, length = 255)
  private String normalizedName;

  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  @Column(name = "deleted_at")
  private Instant deletedAt;

  protected Folder() {
    // JPA
  }

  public Folder(
      UUID id,
      UUID ownerId,
      UUID parentId,
      String name,
      String normalizedName,
      Instant now) {
    this.id = id;
    this.ownerId = ownerId;
    this.parentId = parentId;
    this.name = name;
    this.normalizedName = normalizedName;
    this.createdAt = now;
    this.updatedAt = now;
  }

  public UUID getId() {
    return id;
  }

  public UUID getOwnerId() {
    return ownerId;
  }

  public UUID getParentId() {
    return parentId;
  }

  public String getName() {
    return name;
  }

  public String getNormalizedName() {
    return normalizedName;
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

  public void rename(String name, String normalizedName, Instant now) {
    this.name = name;
    this.normalizedName = normalizedName;
    this.updatedAt = now;
  }

  public void moveTo(UUID parentId, Instant now) {
    this.parentId = parentId;
    this.updatedAt = now;
  }

  public void softDelete(Instant now) {
    this.deletedAt = now;
    this.updatedAt = now;
  }
}
