package com.cloudvault.upload.service;

import com.cloudvault.audit.AuditAction;
import com.cloudvault.audit.AuditResourceType;
import com.cloudvault.audit.AuditService;
import com.cloudvault.cache.MetadataCache;
import com.cloudvault.common.ApiException;
import com.cloudvault.common.Names;
import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.drive.domain.File;
import com.cloudvault.drive.domain.FileState;
import com.cloudvault.drive.dto.FileDto;
import com.cloudvault.drive.repository.DriveQueryRepository;
import com.cloudvault.drive.repository.FileRepository;
import com.cloudvault.drive.repository.FolderRepository;
import com.cloudvault.drive.service.FolderService;
import com.cloudvault.metrics.CloudVaultMetrics;
import com.cloudvault.quota.QuotaService;
import com.cloudvault.storage.ObjectKeys;
import com.cloudvault.storage.ObjectNotFoundException;
import com.cloudvault.storage.StorageException;
import com.cloudvault.storage.StorageProvider;
import com.cloudvault.storage.StoredObject;
import com.cloudvault.storage.StoredPart;
import com.cloudvault.upload.domain.UploadSession;
import com.cloudvault.upload.domain.UploadState;
import com.cloudvault.upload.dto.CompleteUploadRequest;
import com.cloudvault.upload.dto.CreateUploadRequest;
import com.cloudvault.upload.dto.PresignedPartDto;
import com.cloudvault.upload.dto.UploadPartDto;
import com.cloudvault.upload.dto.UploadSessionDto;
import com.cloudvault.upload.repository.UploadPartRepository;
import com.cloudvault.upload.repository.UploadSessionRepository;
import com.cloudvault.versions.domain.FileVersion;
import com.cloudvault.versions.repository.FileVersionRepository;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Resumable multipart uploads.
 *
 * <p>Binary data never passes through a transaction and is never held whole in memory: a part is
 * either streamed by the client straight to the object store through a presigned URL, or streamed
 * through this service in 8 KiB blocks into a temporary file that the store reads back.
 *
 * <p>Quota is reserved when the session is created and released exactly once — on abort, expiry or
 * failure — or turned into usage on completion. Storage I/O happens outside database transactions,
 * so a crash can leave a session in {@code FINALIZING} with the object already assembled; that
 * state is durable and a later {@code complete} call finishes the job.
 */
@Service
public class UploadService {

  private static final Logger log = LoggerFactory.getLogger(UploadService.class);
  private static final Pattern CHECKSUM = Pattern.compile("[0-9a-fA-F]{64}");
  private static final Pattern CONTENT_TYPE =
      Pattern.compile("[A-Za-z0-9!#$&^_.+-]+/[A-Za-z0-9!#$&^_.+-]+");
  private static final int MAX_REPORTED_MISSING_PARTS = 10;

  private final UploadSessionRepository sessions;
  private final UploadPartRepository parts;
  private final FileRepository files;
  private final FolderRepository folders;
  private final FileVersionRepository versions;
  private final FolderService folderService;
  private final DriveQueryRepository queries;
  private final QuotaService quota;
  private final StorageProvider storage;
  private final AuditService audit;
  private final MetadataCache cache;
  private final UploadCoordination coordination;
  private final CloudVaultProperties properties;
  private final Clock clock;
  private final TransactionTemplate tx;
  private final CloudVaultMetrics metrics;

  public UploadService(
      UploadSessionRepository sessions,
      UploadPartRepository parts,
      FileRepository files,
      FolderRepository folders,
      FileVersionRepository versions,
      FolderService folderService,
      DriveQueryRepository queries,
      QuotaService quota,
      StorageProvider storage,
      AuditService audit,
      MetadataCache cache,
      UploadCoordination coordination,
      CloudVaultProperties properties,
      Clock clock,
      TransactionTemplate tx,
      CloudVaultMetrics metrics) {
    this.sessions = sessions;
    this.parts = parts;
    this.files = files;
    this.folders = folders;
    this.versions = versions;
    this.folderService = folderService;
    this.queries = queries;
    this.quota = quota;
    this.storage = storage;
    this.audit = audit;
    this.cache = cache;
    this.coordination = coordination;
    this.properties = properties;
    this.clock = clock;
    this.tx = tx;
    this.metrics = metrics;
  }

  // ---- Create ---------------------------------------------------------------------------------

  /**
   * Validates the request, reserves quota and starts a multipart upload in the object store.
   * Without {@code fileId} the upload creates a new file; with it, a new version of that file.
   */
  public UploadSessionDto create(UUID userId, CreateUploadRequest request) {
    CloudVaultProperties.Upload limits = properties.upload();
    UUID folderId = request.folderId();
    UUID targetFileId = request.fileId();
    if (folderId != null && targetFileId != null) {
      throw ApiException.validation(
          "folderId", "A new version of a file must not name a folder.");
    }
    // The name of a new file. A version upload has none: it keeps the name of the file it
    // extends, which is read inside the transaction.
    String requestedName = targetFileId == null ? requireNewFileName(request.fileName()) : null;
    long size = request.size();
    if (size > limits.maxFileSize()) {
      throw new ApiException(
          HttpStatus.PAYLOAD_TOO_LARGE,
          "upload.file_too_large",
          "The file exceeds the maximum upload size of " + limits.maxFileSize() + " bytes.");
    }
    int chunkSize = resolveChunkSize(size, request.chunkSize());
    int partCount = partCount(size, chunkSize);
    String checksum = normalizeChecksum(request.checksumSha256(), "checksumSha256");
    String contentType = resolveContentType(request.contentType());
    Instant now = now();
    UUID sessionId = UUID.randomUUID();
    String objectKey = ObjectKeys.random();

    tx.execute(status -> {
      String intendedName = requestedName;
      if (targetFileId != null) {
        // A version keeps the file's name: the session is described by what the file is called.
        File target = files.findByIdAndOwnerId(targetFileId, userId)
            .orElseThrow(() -> ApiException.notFound("File not found."));
        intendedName = target.getDisplayName();
      } else if (folderId != null) {
        folderService.requireFolder(userId, folderId);
      }
      long active = sessions.countByUserIdAndStateAndExpiresAtAfter(userId, UploadState.ACTIVE, now);
      if (active >= limits.maxActivePerUser()) {
        throw ApiException.conflict(
            "upload.too_many_active",
            "Too many uploads are already in progress. Finish or abort one first.");
      }
      quota.reserve(userId, size);
      UploadSession created = new UploadSession(
          sessionId,
          userId,
          folderId,
          targetFileId,
          intendedName,
          Names.normalized(intendedName),
          size,
          chunkSize,
          partCount,
          checksum,
          contentType,
          objectKey,
          size,
          now,
          now.plus(limits.sessionTtl()));
      sessions.save(created);
      audit.record(
          userId,
          AuditAction.UPLOAD_STARTED,
          AuditResourceType.UPLOAD,
          sessionId,
          AuditService.metadata(
              "name", intendedName,
              "folderId", folderId,
              "targetFileId", targetFileId,
              "size", size,
              "partCount", partCount));
      return created;
    });

    String storageUploadId;
    try {
      storageUploadId = storage.createMultipartUpload(objectKey, contentType);
    } catch (RuntimeException exception) {
      // No storage upload to keep: the session fails and the reservation goes back.
      failAndRelease(userId, sessionId, "storage_unavailable");
      throw exception;
    }
    UploadSession attached = tx.execute(status -> {
      UploadSession locked = sessions.findForUpdate(sessionId, userId).orElseThrow(UploadService::notFound);
      locked.attachStorageUpload(storageUploadId, now());
      return locked;
    });
    coordination.recordActivity(sessionId, storageUploadId, 0, 0L);
    return UploadSessionDto.of(attached, List.of());
  }

  // ---- Read -----------------------------------------------------------------------------------

  /** Session state and the parts the store holds, so a client can resume where it stopped. */
  public UploadSessionDto get(UUID userId, UUID sessionId) {
    UploadSession session = load(userId, sessionId);
    Optional<UploadCoordination.Activity> activity = coordination.activity(sessionId);
    return UploadSessionDto.of(
        session,
        describeParts(session),
        activity.map(UploadCoordination.Activity::lastActivityAt).orElse(null),
        activity.map(UploadCoordination.Activity::streamedBytes).orElse(0L));
  }

  // ---- Parts ----------------------------------------------------------------------------------

  /**
   * Streams one part to the object store. Re-sending the same part number replaces the stored
   * part, so a retry after a timeout is safe.
   */
  public UploadPartDto uploadPart(
      UUID userId,
      UUID sessionId,
      int partNumber,
      InputStream body,
      Long contentLength,
      String declaredChecksum) {
    UploadSession session = requireActive(userId, sessionId);
    long expected = expectedPartSize(session, partNumber);
    if (contentLength != null && contentLength != expected) {
      throw ApiException.badRequest(
          "upload.invalid_part_size",
          "Part " + partNumber + " must be exactly " + expected + " bytes.");
    }
    String checksum = normalizeChecksum(declaredChecksum, "X-Content-SHA256");

    Path temporary = temporaryFile();
    try {
      long written = copyBounded(body, temporary, expected);
      if (written != expected) {
        throw ApiException.badRequest(
            "upload.invalid_part_size",
            "Part " + partNumber + " must be exactly " + expected + " bytes.");
      }
      if (checksum != null && !checksum.equals(sha256OfFile(temporary))) {
        throw ApiException.badRequest(
            "upload.checksum_mismatch",
            "Part " + partNumber + " does not match the declared SHA-256 checksum.");
      }
      StoredPart stored = storage.uploadPart(
          session.getObjectKey(), session.getStorageUploadId(), partNumber, temporary);
      boolean recorded = parts.upsert(sessionId, partNumber, expected, checksum, stored.eTag());
      if (!recorded) {
        log.info("Part {} arrived after session {} stopped being active", partNumber, sessionId);
      }
      coordination.recordActivity(
          sessionId, session.getStorageUploadId(), partNumber, parts.sumSizes(sessionId));
      return new UploadPartDto(partNumber, expected, checksum, stored.eTag());
    } finally {
      deleteQuietly(temporary);
    }
  }

  /** A short-lived URL for one {@code PUT} of one part, issued only after authorisation. */
  public PresignedPartDto presignPart(UUID userId, UUID sessionId, int partNumber) {
    UploadSession session = requireActive(userId, sessionId);
    long expected = expectedPartSize(session, partNumber);
    Duration ttl = properties.upload().partPresignTtl();
    URI url = storage.presignUploadPart(
        session.getObjectKey(), session.getStorageUploadId(), partNumber, ttl);
    coordination.recordActivity(
        sessionId, session.getStorageUploadId(), partNumber, parts.sumSizes(sessionId));
    return new PresignedPartDto(partNumber, expected, url, now().plus(ttl));
  }

  // ---- Complete -------------------------------------------------------------------------------

  /**
   * Validates the stored parts, assembles the object and commits File + FileVersion + quota in one
   * transaction. Calling it again on a finished session returns the same file.
   */
  public FileDto complete(UUID userId, UUID sessionId, CompleteUploadRequest request) {
    UploadSession session = load(userId, sessionId);
    if (session.getState() == UploadState.COMPLETED) {
      return FileDto.of(requireFile(userId, session.getFileId()));
    }
    if (session.getState() == UploadState.EXPIRED) {
      throw new ApiException(
          HttpStatus.GONE, "upload.expired", "The upload session has expired.");
    }
    if (session.getState() != UploadState.ACTIVE
        && session.getState() != UploadState.FINALIZING) {
      throw notActive(session);
    }
    if (session.getStorageUploadId() == null) {
      throw ApiException.conflict(
          "upload.not_ready", "The upload session is not ready to be completed yet.");
    }

    String key = session.getObjectKey();
    String storageUploadId = session.getStorageUploadId();
    List<StoredPart> stored = null;
    try {
      stored = storage.listParts(key, storageUploadId);
    } catch (StorageException exception) {
      if (session.getState() == UploadState.ACTIVE) {
        throw exception;
      }
      // FINALIZING and the multipart upload is gone: the object was probably already assembled.
      log.info("Multipart upload of session {} is gone; checking the assembled object", sessionId);
    }
    if (stored != null) {
      validateParts(session, stored, request);
    }

    tx.executeWithoutResult(status -> {
      UploadSession locked =
          sessions.findForUpdate(sessionId, userId).orElseThrow(UploadService::notFound);
      if (locked.getState() == UploadState.ACTIVE) {
        locked.markFinalizing(now());
      }
    });

    try {
      assembleAndVerify(session, stored, storageUploadId);
    } catch (ApiException exception) {
      // A definitive failure: the data cannot become a file, so the session ends and quota returns.
      failAndRelease(userId, sessionId, exception.getCode());
      throw exception;
    }

    CommitOutcome outcome = tx.execute(status -> commitMetadata(userId, sessionId));
    if (outcome.file() != null) {
      return outcome.file();
    }
    deleteObjectQuietly(key);
    if ("not_active".equals(outcome.failure())) {
      throw ApiException.conflict(
          "upload.not_active",
          "The upload session ended before the file could be created.");
    }
    if ("target_file_missing".equals(outcome.failure())) {
      throw ApiException.conflict(
          "upload.target_file_missing", "The file this version belongs to no longer exists.");
    }
    throw ApiException.conflict(
        "upload.target_folder_missing", "The target folder no longer exists.");
  }

  // ---- Abort ----------------------------------------------------------------------------------

  /** Ends the session and releases the reservation. Aborting an ended session does nothing. */
  public void abort(UUID userId, UUID sessionId) {
    String[] cleanup = tx.execute(status -> {
      UploadSession session =
          sessions.findForUpdate(sessionId, userId).orElseThrow(UploadService::notFound);
      if (session.getState() == UploadState.COMPLETED) {
        throw ApiException.conflict(
            "upload.already_completed", "The upload has already completed.");
      }
      if (session.getState() == UploadState.FINALIZING) {
        throw ApiException.conflict(
            "upload.finalizing", "The upload is being finalized and can no longer be aborted.");
      }
      if (session.getState() != UploadState.ACTIVE) {
        return null;
      }
      String[] ids = {session.getObjectKey(), session.getStorageUploadId()};
      session.markAborted(now());
      quota.release(userId, session.getReservationBytes());
      audit.record(
          userId,
          AuditAction.UPLOAD_ABORTED,
          AuditResourceType.UPLOAD,
          sessionId,
          AuditService.metadata("reason", "client"));
      return ids;
    });
    if (cleanup != null) {
      abortMultipartQuietly(cleanup[0], cleanup[1]);
      coordination.forget(sessionId);
    }
  }

  // ---- Internals ------------------------------------------------------------------------------

  /**
   * Locks the session and returns it detached. A session past its expiry is expired here, so every
   * caller observes the same state and the reservation is never held longer than the session lives.
   */
  private UploadSession load(UUID userId, UUID sessionId) {
    return tx.execute(status -> {
      UploadSession session =
          sessions.findForUpdate(sessionId, userId).orElseThrow(UploadService::notFound);
      expireIfStale(session, now());
      return session;
    });
  }

  private void expireIfStale(UploadSession session, Instant now) {
    if (session.getState() != UploadState.ACTIVE || !session.isExpiredAt(now)) {
      return;
    }
    String key = session.getObjectKey();
    String storageUploadId = session.getStorageUploadId();
    session.markExpired(now);
    quota.release(session.getUserId(), session.getReservationBytes());
    audit.record(
        session.getUserId(),
        AuditAction.UPLOAD_EXPIRED,
        AuditResourceType.UPLOAD,
        session.getId(),
        AuditService.metadata("reason", "expired"));
    abortMultipartQuietly(key, storageUploadId);
    coordination.forget(session.getId());
  }

  private UploadSession requireActive(UUID userId, UUID sessionId) {
    UploadSession session = load(userId, sessionId);
    if (session.getState() == UploadState.EXPIRED) {
      throw new ApiException(
          HttpStatus.GONE, "upload.expired", "The upload session has expired.");
    }
    if (session.getState() != UploadState.ACTIVE) {
      throw notActive(session);
    }
    if (session.getStorageUploadId() == null) {
      throw ApiException.conflict(
          "upload.not_ready", "The upload session is not ready to accept parts yet.");
    }
    return session;
  }

  private static ApiException notActive(UploadSession session) {
    return ApiException.conflict(
        "upload.not_active",
        "The upload session is " + session.getState().name().toLowerCase(Locale.ROOT) + ".");
  }

  private static ApiException notFound() {
    return ApiException.notFound("Upload session not found.");
  }

  private File requireFile(UUID ownerId, UUID fileId) {
    return files.findByIdAndOwnerId(fileId, ownerId)
        .orElseThrow(() -> ApiException.notFound("File not found."));
  }

  private List<UploadPartDto> describeParts(UploadSession session) {
    Map<Integer, String> checksums = new HashMap<>();
    for (UploadPartRepository.UploadPartRow row : parts.findBySessionId(session.getId())) {
      checksums.put(row.partNumber(), row.checksum());
    }
    List<StoredPart> stored = List.of();
    String storageUploadId = session.getStorageUploadId();
    if (storageUploadId != null
        && (session.getState() == UploadState.ACTIVE
            || session.getState() == UploadState.FINALIZING)) {
      try {
        stored = storage.listParts(session.getObjectKey(), storageUploadId);
      } catch (StorageException exception) {
        if (session.getState() == UploadState.ACTIVE) {
          throw exception;
        }
        // Already assembled: nothing left to list.
        stored = List.of();
      }
    }
    return stored.stream()
        .map(part -> new UploadPartDto(
            part.partNumber(), part.size(), checksums.get(part.partNumber()), part.eTag()))
        .toList();
  }

  private void validateParts(
      UploadSession session, List<StoredPart> stored, CompleteUploadRequest request) {
    Map<Integer, StoredPart> byNumber = new LinkedHashMap<>();
    for (StoredPart part : stored) {
      byNumber.put(part.partNumber(), part);
    }
    List<Integer> missing = new ArrayList<>();
    for (int number = 1; number <= session.getPartCount(); number++) {
      StoredPart part = byNumber.get(number);
      if (part == null) {
        missing.add(number);
        continue;
      }
      long expected = session.expectedPartSize(number);
      if (part.size() != expected) {
        throw ApiException.conflict(
            "upload.invalid_part_size",
            "Part " + number + " is " + part.size() + " bytes but " + expected + " were expected.");
      }
    }
    if (!missing.isEmpty()) {
      throw ApiException.conflict(
          "upload.incomplete", "Parts are missing: " + summarize(missing) + ".");
    }
    if (stored.size() != session.getPartCount()) {
      throw ApiException.conflict(
          "upload.unexpected_part", "The object store holds parts that do not belong to this upload.");
    }
    List<CompleteUploadRequest.Part> claimed = request == null ? null : request.parts();
    if (claimed != null) {
      if (claimed.size() != stored.size()) {
        throw ApiException.conflict(
            "upload.part_mismatch", "The submitted part list does not match the stored parts.");
      }
      for (CompleteUploadRequest.Part part : claimed) {
        StoredPart actual = byNumber.get(part.partNumber());
        if (actual == null
            || !stripQuotes(actual.eTag()).equals(stripQuotes(part.eTag()))) {
          throw ApiException.conflict(
              "upload.part_mismatch",
              "Part " + part.partNumber() + " does not match the stored part.");
        }
      }
    }
  }

  /**
   * Assembles the object and checks it against what was declared. Throws {@link ApiException} for a
   * definitive failure (the session must end) and {@link StorageException} for a transient one (the
   * client may call {@code complete} again).
   */
  private void assembleAndVerify(
      UploadSession session, List<StoredPart> stored, String storageUploadId) {
    String key = session.getObjectKey();
    if (stored != null) {
      try {
        storage.completeMultipartUpload(key, storageUploadId, stored);
      } catch (StorageException exception) {
        // A concurrent or earlier attempt may already have assembled the object; stat decides.
        log.info(
            "Could not assemble the multipart upload of session {} ({}); checking the object",
            session.getId(),
            exception.getMessage());
      }
    }
    StoredObject object;
    try {
      object = storage.stat(key);
    } catch (ObjectNotFoundException exception) {
      throw ApiException.conflict(
          "upload.finalization_failed",
          "The uploaded parts could not be assembled. Start the upload again.");
    }
    if (object.size() != session.getTotalSize()) {
      throw ApiException.conflict(
          "upload.size_mismatch",
          "The assembled object is " + object.size() + " bytes but "
              + session.getTotalSize() + " were declared.");
    }
    if (session.getExpectedChecksum() != null) {
      String actual = sha256OfStream(storage.open(key));
      if (!session.getExpectedChecksum().equals(actual)) {
        throw ApiException.conflict(
            "upload.checksum_mismatch",
            "The uploaded content does not match the declared SHA-256 checksum.");
      }
    }
  }

  /** Writes File + FileVersion, turns the reservation into usage and closes the session. */
  private CommitOutcome commitMetadata(UUID userId, UUID sessionId) {
    UploadSession session =
        sessions.findForUpdate(sessionId, userId).orElseThrow(UploadService::notFound);
    if (session.getState() == UploadState.COMPLETED) {
      return new CommitOutcome(FileDto.of(requireFile(userId, session.getFileId())), null);
    }
    if (session.getState() != UploadState.FINALIZING) {
      return new CommitOutcome(null, "not_active");
    }
    queries.lockOwnerTree(userId);
    UUID folderId = session.getTargetFolderId();
    UUID targetFileId = session.getTargetFileId();
    Instant now = now();
    if (targetFileId != null) {
      Optional<File> target = files.findByIdAndOwnerId(targetFileId, userId);
      if (target.isEmpty()) {
        return failTargetMissing(session, "target_file_missing", now);
      }
      return commitVersion(userId, session, target.get(), now);
    }
    if (folderId != null && folders.findByIdAndOwnerId(folderId, userId).isEmpty()) {
      return failTargetMissing(session, "target_folder_missing", now);
    }

    UUID fileId = UUID.randomUUID();
    UUID versionId = UUID.randomUUID();
    File file = files.save(new File(
        fileId,
        userId,
        folderId,
        session.getIntendedName(),
        session.getNormalizedName(),
        FileState.ACTIVE,
        now));
    // The file row must exist before its version, and the version before the pointer back to it.
    files.flush();
    versions.save(new FileVersion(
        versionId,
        fileId,
        1,
        session.getObjectKey(),
        session.getTotalSize(),
        session.getExpectedChecksum(),
        session.getContentType(),
        now));
    file.attachVersion(versionId, now);
    quota.commit(userId, session.getReservationBytes(), session.getTotalSize());
    session.markCompleted(fileId, now);
    parts.deleteBySessionId(sessionId);
    metrics.uploadCompleted(session.getTotalSize());
    audit.record(
        userId,
        AuditAction.FILE_UPLOADED,
        AuditResourceType.FILE,
        fileId,
        AuditService.metadata(
            "name", session.getIntendedName(),
            "folderId", folderId,
            "size", session.getTotalSize(),
            "versionId", versionId,
            "uploadSessionId", sessionId));
    cache.evictOwnerAfterCommit(userId);
    coordination.forget(sessionId);
    return new CommitOutcome(FileDto.of(file), null);
  }

  /**
   * Appends a version to a file that already exists: one new immutable row, and the file's pointer
   * moves to it. The unique (file_id, version_number) index is the backstop if two completions for
   * one file ever ran at once; the per-owner tree lock is what prevents that.
   */
  private CommitOutcome commitVersion(
      UUID userId, UploadSession session, File file, Instant now) {
    UUID fileId = file.getId();
    UUID versionId = UUID.randomUUID();
    int versionNumber = versions.findMaxVersionNumber(fileId) + 1;
    versions.saveAndFlush(new FileVersion(
        versionId,
        fileId,
        versionNumber,
        session.getObjectKey(),
        session.getTotalSize(),
        session.getExpectedChecksum(),
        session.getContentType(),
        now));
    file.attachVersion(versionId, now);
    quota.commit(userId, session.getReservationBytes(), session.getTotalSize());
    session.markCompleted(fileId, now);
    parts.deleteBySessionId(session.getId());
    metrics.uploadCompleted(session.getTotalSize());
    audit.record(
        userId,
        AuditAction.FILE_VERSION_UPLOADED,
        AuditResourceType.FILE,
        fileId,
        AuditService.metadata(
            "name", file.getDisplayName(),
            "size", session.getTotalSize(),
            "versionId", versionId,
            "versionNumber", versionNumber,
            "uploadSessionId", session.getId()));
    cache.evictOwnerAfterCommit(userId);
    coordination.forget(session.getId());
    return new CommitOutcome(FileDto.of(file), null);
  }

  /** The thing the upload was aiming at is gone: the session ends and the reservation returns. */
  private CommitOutcome failTargetMissing(UploadSession session, String reason, Instant now) {
    session.markFailed(reason, now);
    quota.release(session.getUserId(), session.getReservationBytes());
    metrics.uploadFailed(reason);
    audit.record(
        session.getUserId(),
        AuditAction.UPLOAD_FAILED,
        AuditResourceType.UPLOAD,
        session.getId(),
        AuditService.metadata("reason", reason));
    return new CommitOutcome(null, reason);
  }

  /** Marks a live session FAILED, releases its reservation and discards whatever the store holds. */
  private void failAndRelease(UUID userId, UUID sessionId, String reason) {
    String[] cleanup = tx.execute(status -> {
      UploadSession session =
          sessions.findForUpdate(sessionId, userId).orElseThrow(UploadService::notFound);
      if (session.getState() != UploadState.ACTIVE
          && session.getState() != UploadState.FINALIZING) {
        return null;
      }
      String[] ids = {session.getObjectKey(), session.getStorageUploadId()};
      session.markFailed(reason, now());
      quota.release(userId, session.getReservationBytes());
      audit.record(
          userId,
          AuditAction.UPLOAD_FAILED,
          AuditResourceType.UPLOAD,
          sessionId,
          AuditService.metadata("reason", reason));
      return ids;
    });
    if (cleanup != null) {
      metrics.uploadFailed(reason);
      abortMultipartQuietly(cleanup[0], cleanup[1]);
      deleteObjectQuietly(cleanup[0]);
      coordination.forget(sessionId);
    }
  }

  // ---- Request validation ---------------------------------------------------------------------

  /** The name a new file will have; the message matches what bean validation used to answer. */
  private String requireNewFileName(String raw) {
    if (raw == null || raw.isBlank()) {
      throw ApiException.validation("fileName", "File name is required.");
    }
    return Names.normalize(raw, "fileName", "File name", properties.drive().maxNameLength());
  }

  private int resolveChunkSize(long size, Long requested) {
    CloudVaultProperties.Upload limits = properties.upload();
    long chunkSize = requested != null ? requested : limits.defaultChunkSize();
    if (chunkSize < limits.minChunkSize() || chunkSize > limits.maxChunkSize()) {
      throw ApiException.validation(
          "chunkSize",
          "Chunk size must be between " + limits.minChunkSize() + " and "
              + limits.maxChunkSize() + " bytes.");
    }
    int partCount = partCount(size, chunkSize);
    if (partCount > limits.maxParts()) {
      throw new ApiException(
          HttpStatus.PAYLOAD_TOO_LARGE,
          "upload.too_many_parts",
          "The file needs " + partCount + " parts at this chunk size; the maximum is "
              + limits.maxParts() + ".");
    }
    return (int) chunkSize;
  }

  private static int partCount(long size, long chunkSize) {
    return (int) ((size + chunkSize - 1) / chunkSize);
  }

  private static String normalizeChecksum(String raw, String field) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    String checksum = raw.trim().toLowerCase(Locale.ROOT);
    if (!CHECKSUM.matcher(checksum).matches()) {
      throw ApiException.validation(field, "Checksum must be 64 hexadecimal characters.");
    }
    return checksum;
  }

  private String resolveContentType(String raw) {
    String contentType = raw == null || raw.isBlank()
        ? properties.upload().defaultContentType()
        : raw.trim();
    if (contentType.length() > 255 || !CONTENT_TYPE.matcher(contentType).matches()) {
      throw ApiException.validation("contentType", "Content type must be a 'type/subtype' value.");
    }
    return contentType;
  }

  private static long expectedPartSize(UploadSession session, int partNumber) {
    if (partNumber < 1 || partNumber > session.getPartCount()) {
      throw ApiException.validation(
          "partNumber", "Part number must be between 1 and " + session.getPartCount() + ".");
    }
    return session.expectedPartSize(partNumber);
  }

  // ---- Streaming helpers ----------------------------------------------------------------------

  private static Path temporaryFile() {
    try {
      return Files.createTempFile("cloudvault-part-", ".bin");
    } catch (IOException exception) {
      throw new UncheckedIOException("Could not create a temporary file for the part.", exception);
    }
  }

  /** Copies at most {@code limit} bytes; one byte more is rejected without being written. */
  private static long copyBounded(InputStream body, Path target, long limit) {
    try (InputStream in = new BoundedInputStream(body, limit);
        OutputStream out = Files.newOutputStream(target)) {
      return in.transferTo(out);
    } catch (IOException exception) {
      throw ApiException.badRequest("upload.invalid_body", "The request body could not be read.");
    }
  }

  private static String sha256OfFile(Path file) {
    try (InputStream in = Files.newInputStream(file)) {
      return sha256OfStream(in);
    } catch (IOException exception) {
      throw new UncheckedIOException("Could not read the temporary part file.", exception);
    }
  }

  /** Hashes a stream in 64 KiB blocks; the object is never held in memory. */
  private static String sha256OfStream(InputStream input) {
    try (InputStream in = input) {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] buffer = new byte[64 * 1024];
      int read;
      while ((read = in.read(buffer)) != -1) {
        digest.update(buffer, 0, read);
      }
      return HexFormat.of().formatHex(digest.digest());
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is not available", exception);
    } catch (IOException exception) {
      throw new StorageException("Could not read the object from storage.", exception);
    }
  }

  private void abortMultipartQuietly(String key, String storageUploadId) {
    if (storageUploadId == null) {
      return;
    }
    try {
      storage.abortMultipartUpload(key, storageUploadId);
    } catch (RuntimeException exception) {
      // Storage garbage is reclaimable; the database state is what must be right.
      log.warn("Could not abort multipart upload for {}: {}", key, exception.getMessage());
    }
  }

  private void deleteObjectQuietly(String key) {
    try {
      storage.delete(key);
    } catch (RuntimeException exception) {
      log.warn("Could not delete orphaned object {}: {}", key, exception.getMessage());
    }
  }

  private static void deleteQuietly(Path file) {
    try {
      Files.deleteIfExists(file);
    } catch (IOException exception) {
      log.warn("Could not delete temporary file {}: {}", file, exception.getMessage());
    }
  }

  private static String stripQuotes(String value) {
    if (value == null) {
      return "";
    }
    String trimmed = value.trim();
    return trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")
        ? trimmed.substring(1, trimmed.length() - 1)
        : trimmed;
  }

  private static String summarize(List<Integer> numbers) {
    StringBuilder text = new StringBuilder();
    int shown = Math.min(numbers.size(), MAX_REPORTED_MISSING_PARTS);
    for (int index = 0; index < shown; index++) {
      if (index > 0) {
        text.append(", ");
      }
      text.append(numbers.get(index));
    }
    if (numbers.size() > shown) {
      text.append(" and ").append(numbers.size() - shown).append(" more");
    }
    return text.toString();
  }

  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS);
  }

  /** The result of the metadata transaction: a file, or the reason there is none. */
  private record CommitOutcome(FileDto file, String failure) {}

  /** Fails the request as soon as a part is larger than declared, instead of writing it out. */
  private static final class BoundedInputStream extends InputStream {

    private final InputStream delegate;
    private final long limit;
    private long consumed;

    private BoundedInputStream(InputStream delegate, long limit) {
      this.delegate = delegate;
      this.limit = limit;
    }

    @Override
    public int read() throws IOException {
      int value = delegate.read();
      if (value != -1) {
        count(1);
      }
      return value;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
      int read = delegate.read(buffer, offset, length);
      if (read > 0) {
        count(read);
      }
      return read;
    }

    @Override
    public void close() throws IOException {
      delegate.close();
    }

    private void count(int bytes) {
      consumed += bytes;
      if (consumed > limit) {
        throw ApiException.badRequest(
            "upload.invalid_part_size",
            "The part is larger than the expected " + limit + " bytes.");
      }
    }
  }
}
