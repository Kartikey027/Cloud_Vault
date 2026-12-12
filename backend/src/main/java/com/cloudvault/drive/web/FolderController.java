package com.cloudvault.drive.web;

import com.cloudvault.common.PageRequest;
import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.drive.dto.CreateFolderRequest;
import com.cloudvault.drive.dto.FolderChildrenResponse;
import com.cloudvault.drive.dto.FolderDto;
import com.cloudvault.drive.dto.FolderPatchRequest;
import com.cloudvault.drive.service.DriveListingService;
import com.cloudvault.drive.service.FolderService;
import com.cloudvault.drive.service.TrashService;
import com.cloudvault.identity.security.AuthenticatedUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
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
@RequestMapping("/api/v1/folders")
@Tag(name = "Drive")
public class FolderController {

  private final FolderService folderService;
  private final DriveListingService listingService;
  private final TrashService trashService;
  private final PatchFieldParser patchParser;
  private final CloudVaultProperties properties;

  public FolderController(
      FolderService folderService,
      DriveListingService listingService,
      TrashService trashService,
      PatchFieldParser patchParser,
      CloudVaultProperties properties) {
    this.folderService = folderService;
    this.listingService = listingService;
    this.trashService = trashService;
    this.patchParser = patchParser;
    this.properties = properties;
  }

  @PostMapping
  public ResponseEntity<FolderDto> create(
      @AuthenticationPrincipal AuthenticatedUser user,
      @Valid @RequestBody CreateFolderRequest request) {
    FolderDto folder = folderService.create(
        AuthenticatedUser.require(user).id(), request.name(), request.parentId());
    return ResponseEntity.status(HttpStatus.CREATED).body(folder);
  }

  /** The drive root, which has no id (ADR-002). */
  @GetMapping("/root/children")
  public FolderChildrenResponse rootChildren(
      @AuthenticationPrincipal AuthenticatedUser user,
      @RequestParam(name = "limit", required = false) Integer limit,
      @RequestParam(name = "cursor", required = false) String cursor,
      @RequestParam(name = "sort", required = false) String sort,
      @RequestParam(name = "order", required = false) String order) {
    AuthenticatedUser caller = AuthenticatedUser.require(user);
    return listingService.listChildren(
        caller.id(),
        caller.email(),
        null,
        PageRequest.of(limit, cursor, sort, order, properties.drive()));
  }

  @GetMapping("/{folderId}/children")
  public FolderChildrenResponse children(
      @AuthenticationPrincipal AuthenticatedUser user,
      @PathVariable UUID folderId,
      @RequestParam(name = "limit", required = false) Integer limit,
      @RequestParam(name = "cursor", required = false) String cursor,
      @RequestParam(name = "sort", required = false) String sort,
      @RequestParam(name = "order", required = false) String order) {
    AuthenticatedUser caller = AuthenticatedUser.require(user);
    return listingService.listChildren(
        caller.id(),
        caller.email(),
        folderId,
        PageRequest.of(limit, cursor, sort, order, properties.drive()));
  }

  @PatchMapping("/{folderId}")
  public FolderDto update(
      @AuthenticationPrincipal AuthenticatedUser user,
      @PathVariable UUID folderId,
      @RequestBody FolderPatchRequest request) {
    return folderService.update(
        AuthenticatedUser.require(user).id(),
        folderId,
        patchParser.text(request.name(), "name"),
        patchParser.uuid(request.parentId(), "parentId"));
  }

  @DeleteMapping("/{folderId}")
  public ResponseEntity<Void> delete(
      @AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID folderId) {
    folderService.delete(AuthenticatedUser.require(user).id(), folderId);
    return ResponseEntity.noContent().build();
  }

  @PostMapping("/{folderId}/restore")
  @Operation(summary = "Restore a folder and everything below it from the recycle bin")
  public FolderDto restore(
      @AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID folderId) {
    return trashService.restoreFolder(AuthenticatedUser.require(user).id(), folderId);
  }
}
