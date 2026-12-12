package com.cloudvault.retention;

import com.cloudvault.audit.AuditAction;
import com.cloudvault.audit.AuditResourceType;
import com.cloudvault.audit.AuditService;
import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.drive.repository.DriveQueryRepository;
import com.cloudvault.drive.repository.TrashQueryRepository;
import com.cloudvault.drive.repository.TrashQueryRepository.PurgeCandidate;
import com.cloudvault.drive.repository.TrashQueryRepository.SessionRef;
import com.cloudvault.drive.repository.TrashQueryRepository.StoredObject;
import com.cloudvault.drive.repository.TrashQueryRepository.TrashRow;
import com.cloudvault.quota.QuotaService;
import com.cloudvault.storage.StorageProvider;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The purge sweep of the recycle bin (ADR-010): removes what has been in the bin longer than
 * {@code cloudvault.retention.trash-ttl}.
 *
 * <p>Only the roots of a bin are candidates — a deleted folder takes its whole subtree with it —
 * and every candidate is re-checked inside its own transaction under the owner's tree lock, so a
 * restore that committed first always wins and several instances can run the sweep at once. The
 * database rows go first and the objects afterwards, best effort: a failed object deletion leaves
 * an orphan that reconciliation can reclaim, whereas a row without its object would be a file that
 * cannot be downloaded. An item whose transaction fails is skipped and tried again on the next run.
 */
@Service
public class RetentionService {

  private static final Logger log = LoggerFactory.getLogger(RetentionService.class);
  private static final Set<String> STILL_RESERVING = Set.of("ACTIVE", "FINALIZING");

  private final TrashQueryRepository trash;
  private final DriveQueryRepository queries;
  private final QuotaService quota;
  private final AuditService audit;
  private final StorageProvider storage;
  private final CloudVaultProperties properties;
  private final TransactionTemplate tx;
  private final Clock clock;

  public RetentionService(
      TrashQueryRepository trash,
      DriveQueryRepository queries,
      QuotaService quota,
      AuditService audit,
      StorageProvider storage,
      CloudVaultProperties properties,
      TransactionTemplate tx,
      Clock clock) {
    this.trash = trash;
    this.queries = queries;
    this.quota = quota;
    this.audit = audit;
    this.storage = storage;
    this.properties = properties;
    this.tx = tx;
    this.clock = clock;
  }

  /** Purges everything whose retention window has ended; returns the number of items removed. */
  public int purgeExpired() {
    return purgeExpired(() -> {});
  }

  /**
   * The same sweep with something to run before each item, for a job that has to renew its lease
   * while it works. That callback runs outside the per-item error handling: a lease that is lost
   * ends the sweep instead of counting as an item that failed.
   */
  public int purgeExpired(Runnable betweenItems) {
    Instant cutoff = clock.instant().minus(properties.retention().trashTtl());
    int batchSize = properties.retention().batchSize();
    List<PurgeCandidate> candidates = new ArrayList<>();
    candidates.addAll(trash.purgeCandidates(true, cutoff, batchSize));
    candidates.addAll(trash.purgeCandidates(false, cutoff, batchSize));

    int purged = 0;
    for (PurgeCandidate candidate : candidates) {
      betweenItems.run();
      try {
        if (purge(candidate, cutoff)) {
          purged++;
        }
      } catch (RuntimeException exception) {
        // One item must not stop the sweep; it is still in the bin and the next run retries it.
        log.warn(
            "Could not purge {} {}: {}",
            candidate.folder() ? "folder" : "file",
            candidate.id(),
            exception.getMessage());
      }
    }
    if (purged > 0) {
      log.info("Purged {} item(s) from the recycle bin", purged);
    }
    return purged;
  }

  private boolean purge(PurgeCandidate candidate, Instant cutoff) {
    List<Cleanup> cleanup = tx.execute(status -> {
      queries.lockOwnerTree(candidate.ownerId());
      if (!trash.isPurgeable(candidate.ownerId(), candidate.folder(), candidate.id(), cutoff)) {
        // Restored or already gone since the candidates were read.
        return null;
      }
      Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
      return candidate.folder()
          ? purgeFolder(candidate.ownerId(), candidate.id(), now)
          : purgeFile(candidate.ownerId(), candidate.id(), now);
    });
    if (cleanup == null) {
      return false;
    }
    for (Cleanup step : cleanup) {
      step.run();
    }
    return true;
  }

  private List<Cleanup> purgeFile(UUID ownerId, UUID fileId, Instant now) {
    TrashRow row = trash.findDeleted(ownerId, false, fileId)
        .orElseThrow(() -> new IllegalStateException("The file disappeared before it was purged."));
    List<StoredObject> objects = trash.objectsOfFile(fileId);
    List<Cleanup> cleanup = endSessions(trash.sessionsOfFile(fileId), now);
    trash.detachSessionsOfFile(fileId, now);
    trash.deleteSessionsCreatingFile(fileId);
    trash.deleteFileShares(fileId);
    trash.clearCurrentVersion(fileId);
    trash.deleteFile(ownerId, fileId);
    long bytes = releaseQuota(ownerId, objects);
    audit.record(
        ownerId,
        AuditAction.FILE_PURGED,
        AuditResourceType.FILE,
        fileId,
        AuditService.metadata(
            "name", row.name(), "folderId", row.containerId(), "versions", objects.size(),
            "bytes", bytes));
    cleanup.addAll(deleteObjects(objects));
    return cleanup;
  }

  private List<Cleanup> purgeFolder(UUID ownerId, UUID folderId, Instant now) {
    TrashRow row = trash.findDeleted(ownerId, true, folderId)
        .orElseThrow(() -> new IllegalStateException("The folder disappeared before it was purged."));
    int folderCount = trash.subtreeFolders(ownerId, folderId).size();
    List<StoredObject> objects = trash.objectsInSubtree(ownerId, folderId);
    List<Cleanup> cleanup = endSessions(trash.sessionsInSubtree(ownerId, folderId), now);
    trash.detachSessionsInSubtree(ownerId, folderId, now);
    trash.deleteSessionsCreatingFilesInSubtree(ownerId, folderId);
    trash.deleteSharesInSubtree(ownerId, folderId);
    trash.clearCurrentVersionsInSubtree(ownerId, folderId);
    int fileCount = trash.deleteFilesInSubtree(ownerId, folderId);
    trash.deleteFolderSubtree(ownerId, folderId);
    long bytes = releaseQuota(ownerId, objects);
    audit.record(
        ownerId,
        AuditAction.FOLDER_PURGED,
        AuditResourceType.FOLDER,
        folderId,
        AuditService.metadata(
            "name", row.name(), "parentId", row.containerId(), "folders", folderCount,
            "files", fileCount, "bytes", bytes));
    cleanup.addAll(deleteObjects(objects));
    return cleanup;
  }

  /**
   * Ends the sessions that still hold a reservation for an item that is about to disappear. A
   * session that had already reached its final state has nothing left to release.
   */
  private List<Cleanup> endSessions(List<SessionRef> sessions, Instant now) {
    List<Cleanup> cleanup = new ArrayList<>();
    for (SessionRef session : sessions) {
      if (!STILL_RESERVING.contains(session.state())
          || trash.expireSession(session.id(), now) != 1) {
        continue;
      }
      quota.release(session.userId(), session.reservationBytes());
      audit.record(
          session.userId(),
          AuditAction.UPLOAD_EXPIRED,
          AuditResourceType.UPLOAD,
          session.id(),
          AuditService.metadata("reason", "target_purged"));
      // ACTIVE: the parts are still an unfinished multipart upload. FINALIZING: the object may
      // already have been assembled, so it has to go as well.
      boolean assembled = "FINALIZING".equals(session.state());
      cleanup.add(new Cleanup(session.objectKey(), session.storageUploadId(), assembled));
    }
    return cleanup;
  }

  private long releaseQuota(UUID ownerId, List<StoredObject> objects) {
    long bytes = objects.stream().mapToLong(StoredObject::sizeBytes).sum();
    quota.releaseUsed(ownerId, bytes);
    return bytes;
  }

  private List<Cleanup> deleteObjects(List<StoredObject> objects) {
    List<Cleanup> cleanup = new ArrayList<>();
    for (StoredObject object : objects) {
      cleanup.add(new Cleanup(object.objectKey(), null, true));
    }
    return cleanup;
  }

  /** One best-effort storage step that runs after the database transaction has committed. */
  private final class Cleanup {

    private final String objectKey;
    private final String storageUploadId;
    private final boolean deleteObject;

    private Cleanup(String objectKey, String storageUploadId, boolean deleteObject) {
      this.objectKey = objectKey;
      this.storageUploadId = storageUploadId;
      this.deleteObject = deleteObject;
    }

    private void run() {
      if (storageUploadId != null) {
        try {
          storage.abortMultipartUpload(objectKey, storageUploadId);
        } catch (RuntimeException exception) {
          log.warn(
              "Could not abort the multipart upload for {}: {}", objectKey, exception.getMessage());
        }
      }
      if (deleteObject) {
        try {
          storage.delete(objectKey);
        } catch (RuntimeException exception) {
          log.warn("Could not delete purged object {}: {}", objectKey, exception.getMessage());
        }
      }
    }
  }
}
