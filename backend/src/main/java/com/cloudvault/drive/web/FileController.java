package com.cloudvault.drive.web;

import com.cloudvault.drive.dto.DownloadDto;
import com.cloudvault.drive.dto.FileDto;
import com.cloudvault.drive.dto.FilePatchRequest;
import com.cloudvault.drive.service.FileDownloadService;
import com.cloudvault.drive.service.FileService;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/files")
@Tag(name = "Drive")
public class FileController {

  private final FileService fileService;
  private final FileDownloadService downloadService;
  private final PatchFieldParser patchParser;

  public FileController(
      FileService fileService,
      FileDownloadService downloadService,
      PatchFieldParser patchParser) {
    this.fileService = fileService;
    this.downloadService = downloadService;
    this.patchParser = patchParser;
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
}
