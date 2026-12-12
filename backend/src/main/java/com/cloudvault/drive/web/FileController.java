package com.cloudvault.drive.web;

import com.cloudvault.common.PageRequest;
import com.cloudvault.common.SortField;
import com.cloudvault.common.SortOrder;
import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.drive.dto.DownloadDto;
import com.cloudvault.drive.dto.FileDto;
import com.cloudvault.drive.dto.FilePatchRequest;
import com.cloudvault.drive.dto.VersionPageResponse;
import com.cloudvault.drive.service.FileDownloadService;
import com.cloudvault.drive.service.FileService;
import com.cloudvault.drive.service.FileVersionService;
import com.cloudvault.drive.service.TrashService;
import com.cloudvault.identity.security.AuthenticatedUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/files")
@Tag(name = "Drive")
public class FileController {

  private final FileService fileService;
  private final FileDownloadService downloadService;
  private final FileVersionService versionService;
  private final TrashService trashService;
  private final PatchFieldParser patchParser;
  private final CloudVaultProperties properties;

  public FileController(
      FileService fileService,
      FileDownloadService downloadService,
      FileVersionService versionService,
      TrashService trashService,
      PatchFieldParser patchParser,
      CloudVaultProperties properties) {
    this.fileService = fileService;
    this.downloadService = downloadService;
    this.versionService = versionService;
    this.trashService = trashService;
    this.patchParser = patchParser;
    this.properties = properties;
  }

  @GetMapping("/{fileId}/download")
  @Operation(summary = "Authorise the caller and return a short-lived download URL")
  public DownloadDto download(
      @AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID fileId) {
    AuthenticatedUser caller = AuthenticatedUser.require(user);
    return downloadService.issue(caller.id(), caller.email(), fileId);
  }

  @PatchMapping("/{fileId}")
  public FileDto update(
      @AuthenticationPrincipal AuthenticatedUser user,
      @PathVariable UUID fileId,
      @RequestBody FilePatchRequest request) {
    return fileService.update(
        AuthenticatedUser.require(user).id(),
        fileId,
        patchParser.text(request.displayName(), "displayName"),
        patchParser.uuid(request.folderId(), "folderId"));
  }

  @DeleteMapping("/{fileId}")
  public ResponseEntity<Void> delete(
      @AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID fileId) {
    fileService.delete(AuthenticatedUser.require(user).id(), fileId);
    return ResponseEntity.noContent().build();
  }

  @GetMapping("/{fileId}/versions")
  @Operation(summary = "List the versions of a file, newest first")
  public VersionPageResponse versions(
      @AuthenticationPrincipal AuthenticatedUser user,
      @PathVariable UUID fileId,
      @RequestParam(name = "limit", required = false) Integer limit,
      @RequestParam(name = "cursor", required = false) String cursor) {
    AuthenticatedUser caller = AuthenticatedUser.require(user);
    return versionService.list(
        caller.id(),
        caller.email(),
        fileId,
        PageRequest.fixed(
            limit, cursor, SortField.VERSION_NUMBER, SortOrder.DESC, properties.drive()));
  }

  @PostMapping("/{fileId}/versions/{versionId}/restore")
  @Operation(summary = "Make an earlier version the current one")
  public FileDto restoreVersion(
      @AuthenticationPrincipal AuthenticatedUser user,
      @PathVariable UUID fileId,
      @PathVariable UUID versionId) {
    return versionService.restore(AuthenticatedUser.require(user).id(), fileId, versionId);
  }

  @PostMapping("/{fileId}/restore")
  @Operation(summary = "Restore a file from the recycle bin")
  public FileDto restore(
      @AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID fileId) {
    return trashService.restoreFile(AuthenticatedUser.require(user).id(), fileId);
  }
}
