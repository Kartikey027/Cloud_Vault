package com.cloudvault.upload.web;

import com.cloudvault.drive.dto.FileDto;
import com.cloudvault.identity.security.AuthenticatedUser;
import com.cloudvault.upload.dto.CompleteUploadRequest;
import com.cloudvault.upload.dto.CreateUploadRequest;
import com.cloudvault.upload.dto.PresignedPartDto;
import com.cloudvault.upload.dto.UploadPartDto;
import com.cloudvault.upload.dto.UploadSessionDto;
import com.cloudvault.upload.service.UploadService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.io.IOException;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Resumable multipart uploads: create, resume, upload parts, complete, abort. */
@RestController
@RequestMapping("/api/v1/uploads")
@Tag(name = "Uploads")
public class UploadController {

  private final UploadService uploads;

  public UploadController(UploadService uploads) {
    this.uploads = uploads;
  }

  @PostMapping
  @Operation(summary = "Create an upload session and reserve quota")
  public ResponseEntity<UploadSessionDto> create(
      @AuthenticationPrincipal AuthenticatedUser user,
      @Valid @org.springframework.web.bind.annotation.RequestBody CreateUploadRequest request) {
    UploadSessionDto session = uploads.create(AuthenticatedUser.require(user).id(), request);
    return ResponseEntity.status(HttpStatus.CREATED).body(session);
  }

  @GetMapping("/{uploadId}")
  @Operation(summary = "Get session state and stored parts for resuming")
  public UploadSessionDto get(
      @AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID uploadId) {
    return uploads.get(AuthenticatedUser.require(user).id(), uploadId);
  }

  @PutMapping(value = "/{uploadId}/parts/{partNumber}", consumes = MediaType.ALL_VALUE)
  @Operation(summary = "Upload one part through the API")
  @io.swagger.v3.oas.annotations.parameters.RequestBody(
      description = "The raw bytes of the part.",
      content = @Content(
          mediaType = MediaType.APPLICATION_OCTET_STREAM_VALUE,
          schema = @Schema(type = "string", format = "binary")))
  public UploadPartDto uploadPart(
      @AuthenticationPrincipal AuthenticatedUser user,
      @PathVariable UUID uploadId,
      @PathVariable int partNumber,
      @RequestHeader(value = HttpHeaders.CONTENT_LENGTH, required = false) Long contentLength,
      @RequestHeader(value = "X-Content-SHA256", required = false) String checksum,
      HttpServletRequest request)
      throws IOException {
    return uploads.uploadPart(
        AuthenticatedUser.require(user).id(),
        uploadId,
        partNumber,
        request.getInputStream(),
        contentLength,
        checksum);
  }

  @PostMapping("/{uploadId}/parts/{partNumber}/presign")
  @Operation(summary = "Issue a short-lived URL for uploading one part straight to object storage")
  public PresignedPartDto presignPart(
      @AuthenticationPrincipal AuthenticatedUser user,
      @PathVariable UUID uploadId,
      @PathVariable int partNumber) {
    return uploads.presignPart(AuthenticatedUser.require(user).id(), uploadId, partNumber);
  }

  @PostMapping("/{uploadId}/complete")
  @Operation(summary = "Validate parts, assemble the object and commit the file")
  public FileDto complete(
      @AuthenticationPrincipal AuthenticatedUser user,
      @PathVariable UUID uploadId,
      @Valid @org.springframework.web.bind.annotation.RequestBody(required = false)
          CompleteUploadRequest request) {
    return uploads.complete(AuthenticatedUser.require(user).id(), uploadId, request);
  }

  @PostMapping("/{uploadId}/abort")
  @Operation(summary = "Abort the upload and release the reservation")
  public ResponseEntity<Void> abort(
      @AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID uploadId) {
    uploads.abort(AuthenticatedUser.require(user).id(), uploadId);
    return ResponseEntity.noContent().build();
  }
}
