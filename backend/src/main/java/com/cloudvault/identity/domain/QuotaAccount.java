package com.cloudvault.identity.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

/**
 * Per-user storage accounting. The database enforces {@code used + reserved <= quota} and
 * non-negative counters; {@code version} provides optimistic locking for Phase 5 reservations.
 */
@Entity
@Table(name = "quota_accounts")
public class QuotaAccount {

  @Id
  @Column(name = "user_id", nullable = false, updatable = false)
  private UUID userId;

  @Column(name = "quota_bytes", nullable = false)
  private long quotaBytes;

  @Column(name = "used_bytes", nullable = false)
  private long usedBytes;

  @Column(name = "reserved_bytes", nullable = false)
  private long reservedBytes;

  @Version
  @Column(name = "version", nullable = false)
  private long version;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  protected QuotaAccount() {
    // JPA
  }

  public QuotaAccount(UUID userId, long quotaBytes, Instant now) {
    this.userId = userId;
    this.quotaBytes = quotaBytes;
    this.updatedAt = now;
  }

  public UUID getUserId() {
    return userId;
  }

  public long getQuotaBytes() {
    return quotaBytes;
  }

  public long getUsedBytes() {
    return usedBytes;
  }

  public long getReservedBytes() {
    return reservedBytes;
  }

  public long getAvailableBytes() {
    return quotaBytes - usedBytes - reservedBytes;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }
}
