package com.cloudvault.identity.dto;

import com.cloudvault.identity.domain.QuotaAccount;

public record QuotaDto(
    long quotaBytes,
    long usedBytes,
    long reservedBytes,
    long availableBytes) {

  public static QuotaDto of(QuotaAccount quota) {
    return new QuotaDto(
        quota.getQuotaBytes(),
        quota.getUsedBytes(),
        quota.getReservedBytes(),
        quota.getAvailableBytes());
  }
}
