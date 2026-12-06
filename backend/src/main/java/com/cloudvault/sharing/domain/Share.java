package com.cloudvault.sharing.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * A share of one file or folder. Exactly one of {@code recipientEmail} (a share with a user) and
 * {@code tokenHash} (a link share) is set; the database enforces that. A link's raw token is never
 * stored, only its SHA-256.
 *
 * <p>Revoked shares are kept rather than deleted, so the audit trail and a repeated revoke stay
 * well defined. Revoked and expired shares grant nothing.
 */
@Entity
@Table(name = "shares")
public class Share {

  @Id
  @Column(name = "id", nullable = false, updatable = false)
  private UUID id;

  @Enumerated(EnumType.STRING)
  @Column(name = "resource_type", nullable = false, updatable = false, length = 16)
  private ShareResourceType resourceType;

  @Column(name = "resource_id", nullable = false, updatable = false)
  private UUID resourceId;

  @Column(name = "creator_id", nullable = false, updatable = false)
  private UUID creatorId;

  @Column(name = "recipient_email", updatable = false, length = 254)
  private String recipientEmail;

  @Column(name = "token_hash", updatable = false, length = 64)
  private String tokenHash;

  @Enumerated(EnumType.STRING)
  @Column(name = "permission", nullable = false, updatable = false, length = 16)
  private SharePermission permission;

  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @Column(name = "expires_at", updatable = false)
  private Instant expiresAt;

  @Column(name = "revoked_at")
  private Instant revokedAt;

  protected Share() {
    // JPA
  }

  public Share(
      UUID id,
      ShareResourceType resourceType,
      UUID resourceId,
      UUID creatorId,
      String recipientEmail,
      String tokenHash,
      SharePermission permission,
      Instant createdAt,
      Instant expiresAt) {
    this.id = id;
    this.resourceType = resourceType;
    this.resourceId = resourceId;
    this.creatorId = creatorId;
    this.recipientEmail = recipientEmail;
    this.tokenHash = tokenHash;
    this.permission = permission;
    this.createdAt = createdAt;
    this.expiresAt = expiresAt;
  }

  public UUID getId() {
    return id;
  }

  public ShareResourceType getResourceType() {
    return resourceType;
  }

  public UUID getResourceId() {
    return resourceId;
  }

  public UUID getCreatorId() {
    return creatorId;
  }

  public String getRecipientEmail() {
    return recipientEmail;
  }

  public String getTokenHash() {
    return tokenHash;
  }

  public SharePermission getPermission() {
    return permission;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getExpiresAt() {
    return expiresAt;
  }

  public Instant getRevokedAt() {
    return revokedAt;
  }

  public boolean isLink() {
    return tokenHash != null;
  }

  public boolean isRevoked() {
    return revokedAt != null;
  }

  /** @param now the moment the check is made; an expired share grants nothing */
  public boolean isActiveAt(Instant now) {
    return revokedAt == null && (expiresAt == null || expiresAt.isAfter(now));
  }

  public void revoke(Instant now) {
    this.revokedAt = now;
  }
}
