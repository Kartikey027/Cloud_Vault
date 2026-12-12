package com.cloudvault.quota;

import com.cloudvault.common.ApiException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Quota accounting. Every change is a single conditional {@code UPDATE}, so the row lock taken by
 * PostgreSQL makes "check" and "change" one atomic step: two concurrent reservations cannot both
 * see room for the same bytes. The database constraint {@code used + reserved <= quota} is the
 * backstop if this code is ever wrong.
 *
 * <p>Callers must already be inside a transaction, so a reservation and the row it belongs to
 * commit or roll back together.
 */
@Service
public class QuotaService {

  private final JdbcTemplate jdbc;
  private final Clock clock;

  public QuotaService(JdbcTemplate jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  /** Moves {@code bytes} from available to reserved. Fails without changing anything if they do not fit. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void reserve(UUID userId, long bytes) {
    requirePositive(bytes);
    int updated = jdbc.update(
        """
        UPDATE quota_accounts
           SET reserved_bytes = reserved_bytes + ?,
               version = version + 1,
               updated_at = ?
         WHERE user_id = ?
           AND used_bytes + reserved_bytes + ? <= quota_bytes
        """,
        bytes, now(), userId, bytes);
    if (updated == 0) {
      throw ApiException.conflict(
          "quota.exceeded", "The upload does not fit in the remaining storage quota.");
    }
  }

  /** Returns reserved bytes to available. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void release(UUID userId, long bytes) {
    requireNonNegative(bytes);
    int updated = jdbc.update(
        """
        UPDATE quota_accounts
           SET reserved_bytes = reserved_bytes - ?,
               version = version + 1,
               updated_at = ?
         WHERE user_id = ?
           AND reserved_bytes >= ?
        """,
        bytes, now(), userId, bytes);
    if (updated == 0) {
      throw new IllegalStateException("Cannot release " + bytes + " bytes: no such reservation.");
    }
  }

  /**
   * Turns a reservation into usage: {@code reserved} bytes leave the reservation and {@code used}
   * bytes are added. The two amounts are usually equal; a different {@code used} value lets the
   * caller record what was actually stored.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void commit(UUID userId, long reserved, long used) {
    requireNonNegative(reserved);
    requireNonNegative(used);
    int updated = jdbc.update(
        """
        UPDATE quota_accounts
           SET reserved_bytes = reserved_bytes - ?,
               used_bytes = used_bytes + ?,
               version = version + 1,
               updated_at = ?
         WHERE user_id = ?
           AND reserved_bytes >= ?
           AND used_bytes + reserved_bytes - ? + ? <= quota_bytes
        """,
        reserved, used, now(), userId, reserved, reserved, used);
    if (updated == 0) {
      throw new IllegalStateException(
          "Cannot commit " + reserved + " reserved / " + used + " used bytes for this account.");
    }
  }

  /**
   * Removes bytes that are no longer stored, when a purge deletes versions. Fails without changing
   * anything if the account does not hold them, so a purge can never drive usage below zero.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void releaseUsed(UUID userId, long bytes) {
    requireNonNegative(bytes);
    if (bytes == 0) {
      return;
    }
    int updated = jdbc.update(
        """
        UPDATE quota_accounts
           SET used_bytes = used_bytes - ?,
               version = version + 1,
               updated_at = ?
         WHERE user_id = ?
           AND used_bytes >= ?
        """,
        bytes, now(), userId, bytes);
    if (updated == 0) {
      throw new IllegalStateException(
          "Cannot release " + bytes + " used bytes: the account does not hold them.");
    }
  }

  private OffsetDateTime now() {
    return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
  }

  private static void requirePositive(long bytes) {
    if (bytes <= 0) {
      throw new IllegalArgumentException("Byte amount must be positive.");
    }
  }

  private static void requireNonNegative(long bytes) {
    if (bytes < 0) {
      throw new IllegalArgumentException("Byte amount must not be negative.");
    }
  }
}
