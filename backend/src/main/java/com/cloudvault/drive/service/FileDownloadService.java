package com.cloudvault.drive.service;

import com.cloudvault.common.ApiException;
import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.drive.domain.File;
import com.cloudvault.drive.dto.DownloadDto;
import com.cloudvault.drive.repository.FileRepository;
import com.cloudvault.storage.StorageProvider;
import com.cloudvault.versions.domain.FileVersion;
import com.cloudvault.versions.repository.FileVersionRepository;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Issues download URLs. The caller is authorised first and only then is a short-lived URL for one
 * object minted; the URL itself carries no application credentials and grants nothing else.
 */
@Service
public class FileDownloadService {

  private final FileRepository files;
  private final FileVersionRepository versions;
  private final StorageProvider storage;
  private final CloudVaultProperties properties;
  private final Clock clock;

  public FileDownloadService(
      FileRepository files,
      FileVersionRepository versions,
      StorageProvider storage,
      CloudVaultProperties properties,
      Clock clock) {
    this.files = files;
    this.versions = versions;
    this.storage = storage;
    this.properties = properties;
    this.clock = clock;
  }

  public DownloadDto issue(UUID ownerId, UUID fileId) {
    // A file that does not exist, is deleted, or belongs to somebody else is always "not found".
    File file = files.findByIdAndOwnerId(fileId, ownerId)
        .orElseThrow(() -> ApiException.notFound("File not found."));
    UUID versionId = file.getCurrentVersionId();
    if (versionId == null) {
      throw ApiException.conflict("file.no_content", "The file has no uploaded content.");
    }
    FileVersion version = versions.findByIdAndFileId(versionId, fileId)
        .orElseThrow(() -> ApiException.conflict("file.no_content", "The file has no uploaded content."));
    Duration ttl = properties.storage().presignTtl();
    URI url = storage.presignGet(version.getObjectKey(), ttl, file.getDisplayName());
    return new DownloadDto(
        fileId,
        versionId,
        file.getDisplayName(),
        version.getSizeBytes(),
        version.getContentType(),
        url,
        clock.instant().plus(ttl));
  }
}
