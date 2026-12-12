package com.cloudvault.jobs.service;

import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.jobs.repository.VersionMetadataRepository;
import com.cloudvault.jobs.repository.VersionMetadataRepository.VersionRef;
import com.cloudvault.storage.ObjectNotFoundException;
import com.cloudvault.storage.StorageException;
import com.cloudvault.storage.StorageProvider;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Measures the versions whose client declared no checksum: the SHA-256 of the stored object and the
 * content type its first bytes point at. The object is streamed, never held in memory, and the
 * result is written once, beside the immutable version row (ADR-010, ADR-011).
 */
@Service
public class ChecksumExtractionService {

  private static final Logger log = LoggerFactory.getLogger(ChecksumExtractionService.class);
  private static final int HEAD_BYTES = 512;
  private static final int BLOCK_BYTES = 64 * 1024;

  private final VersionMetadataRepository versions;
  private final StorageProvider storage;
  private final CloudVaultProperties properties;

  public ChecksumExtractionService(
      VersionMetadataRepository versions,
      StorageProvider storage,
      CloudVaultProperties properties) {
    this.versions = versions;
    this.storage = storage;
    this.properties = properties;
  }

  /** Measures up to one batch of versions; returns how many got their metadata. */
  public int extract(JobContext context) {
    List<VersionRef> pending = versions.versionsWithoutMetadata(properties.jobs().batchSize());
    int extracted = 0;
    for (VersionRef version : pending) {
      context.heartbeat();
      try {
        Measurement measurement = measure(version.objectKey());
        if (versions.saveMetadata(version.id(), measurement.sha256(), measurement.contentType())) {
          extracted++;
        }
      } catch (ObjectNotFoundException exception) {
        // Nothing to measure. The next run looks again; a version whose object is gone for good
        // simply never gets metadata.
        log.warn("Version {} has no object in storage; nothing was measured", version.id());
      }
    }
    return extracted;
  }

  private Measurement measure(String objectKey) {
    try (InputStream in = storage.open(objectKey)) {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] head = new byte[HEAD_BYTES];
      int headLength = 0;
      byte[] buffer = new byte[BLOCK_BYTES];
      int read;
      while ((read = in.read(buffer)) != -1) {
        digest.update(buffer, 0, read);
        if (headLength < HEAD_BYTES) {
          int copy = Math.min(read, HEAD_BYTES - headLength);
          System.arraycopy(buffer, 0, head, headLength, copy);
          headLength += copy;
        }
      }
      return new Measurement(
          HexFormat.of().formatHex(digest.digest()),
          ContentTypes.detect(Arrays.copyOf(head, headLength)));
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is not available", exception);
    } catch (IOException exception) {
      throw new StorageException("Could not read the object from storage.", exception);
    }
  }

  private record Measurement(String sha256, String contentType) {}
}
