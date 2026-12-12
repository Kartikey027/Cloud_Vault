package com.cloudvault.drive.service;

import com.cloudvault.common.ApiException;
import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.drive.domain.File;
import com.cloudvault.drive.dto.DownloadDto;
import com.cloudvault.drive.repository.FileRepository;
import com.cloudvault.sharing.domain.SharePermission;
import com.cloudvault.sharing.service.ShareAccessService;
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
 *
 * The owner may always download. Anybody else needs an active share with download permission on
 * the file or on a folder above it, checked against PostgreSQL on every request (ADR-009).
 */
@Service
public class FileDownloadService {

  private final FileRepository files;
  private final FileVersionRepository versions;
  private final ShareAccessService access;
  private final StorageProvider storage;
  private final CloudVaultProperties properties;
  private final Clock clock;

  public FileDownloadService(
      FileRepository files,
      FileVersionRepository versions,
      ShareAccessService access,
      StorageProvider storage,
      CloudVaultProperties properties,
      Clock clock) {
    this.files = files;
    this.versions = versions;
    this.access = access;
    this.storage = storage;
    this.properties = properties;
    this.clock = clock;
  }

  public DownloadDto issue(UUID callerId, String callerEmail, UUID fileId) {
    File file = files.findById(fileId)
        .orElseThrow(() -> ApiException.notFound("File not found."));
    if (!file.getOwnerId().equals(callerId)) {
      // Not the owner: only an active share with download permission opens the file. Anything
      // else is reported exactly like a file that does not exist, so ids cannot be probed.
      SharePermission permission = access.permissionOnFile(callerEmail, fileId)
          .orElseThrow(() -> ApiException.notFound("File not found."));
      if (!permission.includes(SharePermission.DOWNLOAD)) {
        throw ApiException.forbidden(
            "share.download_not_allowed",
            "Your share on this file does not allow downloads.");
      }
    }
    return issueFor(file);
  }

  /** Issues the URL for a file the caller has already been authorised for. */
  public DownloadDto issueFor(File file) {
    UUID fileId = file.getId();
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
