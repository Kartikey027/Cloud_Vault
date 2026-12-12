package com.cloudvault.jobs.service;

import com.cloudvault.audit.AuditAction;
import com.cloudvault.audit.AuditResourceType;
import com.cloudvault.audit.AuditService;
import com.cloudvault.config.CloudVaultProperties;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Recomputes the quota counters from the rows: {@code used_bytes} is the size of every stored
 * version, the recycle bin included, and {@code reserved_bytes} the reservations of the upload
 * sessions that have not ended (ADR-010). A counter that drifted — a bug, a manual fix — is
 * corrected and the correction is audited.
 */
@Service
public class QuotaRepairService {

  private static final Logger log = LoggerFactory.getLogger(QuotaRepairService.class);

  private final JdbcTemplate jdbc;
  private final AuditService audit;
  private final TransactionTemplate tx;
  private final CloudVaultProperties properties;
  private final Clock clock;

  public QuotaRepairService(
      JdbcTemplate jdbc,
      AuditService audit,
      TransactionTemplate tx,
      CloudVaultProperties properties,
      Clock clock) {
    this.jdbc = jdbc;
    this.audit = audit;
    this.tx = tx;
    this.properties = properties;
    this.clock = clock;
  }

  /** Checks up to one batch of accounts; returns how many were corrected. */
  public int repair(JobContext context) {
    List<UUID> accounts = jdbc.queryForList(
        "SELECT user_id FROM quota_accounts ORDER BY user_id LIMIT ?",
        UUID.class,
        properties.jobs().batchSize());
    int repaired = 0;
    int failed = 0;
    for (UUID userId : accounts) {
      context.heartbeat();
      try {
        if (repairAccount(userId)) {
          repaired++;
        }
      } catch (RuntimeException exception) {
        // One account must not stop the others; the job fails at the end so the failure is visible.
        log.warn("Could not repair the quota of {}: {}", userId, exception.getMessage());
        failed++;
      }
    }
    if (failed > 0) {
      throw new IllegalStateException("Could not repair the quota of " + failed + " account(s)");
    }
    return repaired;
  }

  private boolean repairAccount(UUID userId) {
    return Boolean.TRUE.equals(tx.execute(status -> {
      // Locking the account row keeps a reservation or a completion for this user from committing
      // between the sums below and the correction, because every quota change holds the same lock.
      List<Account> locked = jdbc.query(
          "SELECT used_bytes, reserved_bytes FROM quota_accounts WHERE user_id = ? FOR UPDATE",
          (resultSet, rowNumber) ->
              new Account(resultSet.getLong("used_bytes"), resultSet.getLong("reserved_bytes")),
          userId);
      if (locked.isEmpty()) {
        // The account was removed between the list and the lock.
        return false;
      }
      Account account = locked.get(0);
      long used = jdbc.queryForObject(
          """
          SELECT COALESCE(SUM(v.size_bytes), 0)::bigint
            FROM file_versions v
            JOIN files f ON f.id = v.file_id
           WHERE f.owner_id = ?
          """,
          Long.class,
          userId);
      long reserved = jdbc.queryForObject(
          """
          SELECT COALESCE(SUM(reservation_bytes), 0)::bigint
            FROM upload_sessions
           WHERE user_id = ? AND state IN ('ACTIVE', 'FINALIZING')
          """,
          Long.class,
          userId);
      if (account.used() == used && account.reserved() == reserved) {
        return false;
      }
      jdbc.update(
          """
          UPDATE quota_accounts
             SET used_bytes = ?, reserved_bytes = ?, version = version + 1, updated_at = ?
           WHERE user_id = ?
          """,
          used, reserved, OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC), userId);
      audit.record(
          userId,
          AuditAction.QUOTA_REPAIRED,
          AuditResourceType.USER,
          userId,
          AuditService.metadata(
              "usedBefore", account.used(),
              "usedAfter", used,
              "reservedBefore", account.reserved(),
              "reservedAfter", reserved));
      return true;
    }));
  }

  private record Account(long used, long reserved) {}
}
