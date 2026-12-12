package com.cloudvault.upload.service;

import com.cloudvault.audit.AuditAction;
import com.cloudvault.audit.AuditResourceType;
import com.cloudvault.audit.AuditService;
import com.cloudvault.quota.QuotaService;
import com.cloudvault.storage.StorageProvider;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Releases the quota held by abandoned uploads. Clients that never come back — a closed tab, a lost
 * connection — would otherwise keep their reservation until they touched the session again.
 *
 * <p>The database transition happens first and commits on its own; discarding the multipart upload
 * in the object store is best effort afterwards. Storage garbage can be reclaimed later, a quota
 * that stays reserved cannot.
 */
@Service
public class UploadMaintenanceService {

  private static final Logger log = LoggerFactory.getLogger(UploadMaintenanceService.class);
  private static final int BATCH_SIZE = 200;

  private final JdbcTemplate jdbc;
  private final QuotaService quota;
  private final AuditService audit;
  private final StorageProvider storage;
  private final UploadService uploads;
  private final TransactionTemplate tx;
  private final Clock clock;

  public UploadMaintenanceService(
      JdbcTemplate jdbc,
      QuotaService quota,
      AuditService audit,
      StorageProvider storage,
      UploadService uploads,
      TransactionTemplate tx,
      Clock clock) {
    this.jdbc = jdbc;
    this.quota = quota;
    this.audit = audit;
    this.storage = storage;
    this.uploads = uploads;
    this.tx = tx;
    this.clock = clock;
  }

  /**
   * Runs both maintenance passes and returns the number of sessions that were expired or finished.
   * Rows locked by another instance are skipped, so several instances can run this at the same time.
   */
  public int expireStaleSessions() {
    return expireStaleSessions(() -> {});
  }

  /**
   * The same passes with something to run before each finalization that is finished, for a job that
   * has to renew its lease while it works. That callback runs outside the per-session error
   * handling: a lease that is lost ends the pass instead of counting as a session that failed.
   */
  public int expireStaleSessions(Runnable betweenSessions) {
    int expired = expireAbandonedSessions();
    int reconciled = reconcileInterruptedFinalizations(betweenSessions);
    return expired + reconciled;
  }

  /** Releases the reservation of sessions nobody came back to. */
  public int expireAbandonedSessions() {
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    OffsetDateTime timestamp = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
    List<ExpiredUpload> expired = tx.execute(status -> {
      List<ExpiredUpload> rows = jdbc.query(
          """
          SELECT id, user_id, object_key, storage_upload_id, reservation_bytes
            FROM upload_sessions
           WHERE state = 'ACTIVE' AND expires_at <= ?
           ORDER BY expires_at
           LIMIT ?
           FOR UPDATE SKIP LOCKED
          """,
          (resultSet, rowNumber) -> new ExpiredUpload(
              resultSet.getObject("id", UUID.class),
              resultSet.getObject("user_id", UUID.class),
              resultSet.getString("object_key"),
              resultSet.getString("storage_upload_id"),
              resultSet.getLong("reservation_bytes")),
          timestamp,
          BATCH_SIZE);
      for (ExpiredUpload row : rows) {
        int updated = jdbc.update(
            "UPDATE upload_sessions SET state = 'EXPIRED', storage_upload_id = NULL, updated_at = ? "
                + "WHERE id = ? AND state = 'ACTIVE'",
            timestamp,
            row.id());
        if (updated == 1) {
          quota.release(row.userId(), row.reservationBytes());
          audit.record(
              row.userId(),
              AuditAction.UPLOAD_EXPIRED,
              AuditResourceType.UPLOAD,
              row.id(),
              AuditService.metadata("reason", "sweeper"));
        }
      }
      return rows;
    });
    if (expired == null || expired.isEmpty()) {
      return 0;
    }
    for (ExpiredUpload row : expired) {
      if (row.storageUploadId() == null) {
        continue;
      }
      try {
        storage.abortMultipartUpload(row.objectKey(), row.storageUploadId());
      } catch (RuntimeException exception) {
        log.warn("Could not abort the multipart upload of expired session {}: {}",
            row.id(), exception.getMessage());
      }
    }
    log.info("Expired {} stale upload session(s)", expired.size());
    return expired.size();
  }

  /**
   * Finishes sessions that were interrupted after the object had been assembled but before the
   * metadata commit. Completion is idempotent, so a session another request is already finishing is
   * simply completed twice with the same result.
   */
  public int reconcileInterruptedFinalizations() {
    return reconcileInterruptedFinalizations(() -> {});
  }

  private int reconcileInterruptedFinalizations(Runnable betweenSessions) {
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    List<InterruptedUpload> interrupted = tx.execute(status -> jdbc.query(
        """
        SELECT id, user_id
          FROM upload_sessions
         WHERE state = 'FINALIZING' AND expires_at <= ?
         ORDER BY expires_at
         LIMIT ?
         FOR UPDATE SKIP LOCKED
        """,
        (resultSet, rowNumber) -> new InterruptedUpload(
            resultSet.getObject("id", UUID.class),
            resultSet.getObject("user_id", UUID.class)),
        OffsetDateTime.ofInstant(now, ZoneOffset.UTC),
        BATCH_SIZE));
    if (interrupted == null || interrupted.isEmpty()) {
      return 0;
    }
    int reconciled = 0;
    for (InterruptedUpload row : interrupted) {
      betweenSessions.run();
      try {
        uploads.complete(row.userId(), row.id(), null);
        reconciled++;
      } catch (RuntimeException exception) {
        // A definitive failure has already ended the session; a transient one leaves it for the
        // next sweep.
        log.warn("Could not reconcile interrupted upload {}: {}", row.id(), exception.getMessage());
      }
    }
    log.info("Reconciled {} interrupted upload finalization(s)", reconciled);
    return reconciled;
  }

  private record ExpiredUpload(
      UUID id,
      UUID userId,
      String objectKey,
      String storageUploadId,
      long reservationBytes) {}

  private record InterruptedUpload(UUID id, UUID userId) {}
}
