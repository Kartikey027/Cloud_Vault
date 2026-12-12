package com.cloudvault.jobs.service;

import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.jobs.repository.ReconciliationRepository;
import com.cloudvault.storage.MultipartUploadInfo;
import com.cloudvault.storage.ObjectKeys;
import com.cloudvault.storage.StorageProvider;
import com.cloudvault.storage.StoredObjectInfo;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Reclaims what the object store holds and the database no longer refers to (ADR-011).
 *
 * <p>Two things are never touched: anything a version row or a live upload session still refers to,
 * and anything younger than the grace period. The second rule covers the moment in which a
 * multipart upload exists but the session has not been given its storage id yet, and it keeps a
 * mistake in the reference set from deleting an object that was only just written. Keys that are
 * not {@code objects/<uuid>} are left alone as well: they are not ours.
 */
@Service
public class StorageReconciliationService {

  private static final Logger log = LoggerFactory.getLogger(StorageReconciliationService.class);

  private final StorageProvider storage;
  private final ReconciliationRepository references;
  private final CloudVaultProperties properties;
  private final Clock clock;

  public StorageReconciliationService(
      StorageProvider storage,
      ReconciliationRepository references,
      CloudVaultProperties properties,
      Clock clock) {
    this.storage = storage;
    this.references = references;
    this.properties = properties;
    this.clock = clock;
  }

  /** Aborts the multipart uploads no live session refers to; returns how many were aborted. */
  public int abortStrayMultipartUploads(JobContext context) {
    Instant cutoff = clock.instant().minus(properties.jobs().orphanGrace());
    Set<String> live = references.liveMultipartUploadIds();
    int aborted = 0;
    int failed = 0;
    for (MultipartUploadInfo upload : storage.listMultipartUploads()) {
      if (!ObjectKeys.isValid(upload.key())
          || live.contains(upload.uploadId())
          || upload.initiated() == null
          || upload.initiated().isAfter(cutoff)) {
        continue;
      }
      context.heartbeat();
      try {
        storage.abortMultipartUpload(upload.key(), upload.uploadId());
        aborted++;
      } catch (RuntimeException exception) {
        log.warn("Could not abort the stray multipart upload for {}: {}", upload.key(),
            exception.getMessage());
        failed++;
      }
    }
    if (failed > 0) {
      throw new IllegalStateException("Could not abort " + failed + " stray multipart upload(s)");
    }
    return aborted;
  }

  /** Deletes the objects no row refers to; returns how many were deleted. */
  public int deleteUnreferencedObjects(JobContext context) {
    Instant cutoff = clock.instant().minus(properties.jobs().orphanGrace());
    Set<String> referenced = references.referencedObjectKeys();
    int deleted = 0;
    List<String> failed = new ArrayList<>();
    for (StoredObjectInfo object : storage.listObjects()) {
      if (!ObjectKeys.isValid(object.key())
          || referenced.contains(object.key())
          || object.lastModified() == null
          || object.lastModified().isAfter(cutoff)) {
        continue;
      }
      context.heartbeat();
      try {
        storage.delete(object.key());
        deleted++;
      } catch (RuntimeException exception) {
        log.warn("Could not delete the unreferenced object {}: {}", object.key(),
            exception.getMessage());
        failed.add(object.key());
      }
    }
    if (!failed.isEmpty()) {
      throw new IllegalStateException(
          "Could not delete " + failed.size() + " unreferenced object(s)");
    }
    return deleted;
  }
}
