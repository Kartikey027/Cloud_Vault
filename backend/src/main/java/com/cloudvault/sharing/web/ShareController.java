package com.cloudvault.sharing.web;

import com.cloudvault.common.PageRequest;
import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.drive.dto.DownloadDto;
import com.cloudvault.drive.dto.FolderChildrenResponse;
import com.cloudvault.identity.security.AuthenticatedUser;
import com.cloudvault.sharing.domain.ShareResourceType;
import com.cloudvault.sharing.dto.CreateShareRequest;
import com.cloudvault.sharing.dto.CreateShareResponse;
import com.cloudvault.sharing.dto.ShareDto;
import com.cloudvault.sharing.dto.SharedResourceDto;
import com.cloudvault.sharing.dto.SharedWithMeResponse;
import com.cloudvault.sharing.service.ShareService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Sharing. The management endpoints need an access token; the {@code /{token}/...} endpoints are
 * the public link surface and are authorised by the link token alone (see {@code SecurityConfig}).
 */
@RestController
@RequestMapping("/api/v1/shares")
@Tag(name = "Sharing")
public class ShareController {

  private final ShareService shareService;
  private final CloudVaultProperties properties;

  public ShareController(ShareService shareService, CloudVaultProperties properties) {
    this.shareService = shareService;
    this.properties = properties;
  }

  @PostMapping
  @Operation(summary = "Share a file or folder with a user, or create a link")
  public ResponseEntity<CreateShareResponse> create(
      @AuthenticationPrincipal AuthenticatedUser user,
      @Valid @RequestBody CreateShareRequest request) {
    CreateShareResponse response = shareService.create(AuthenticatedUser.require(user), request);
    return ResponseEntity.status(HttpStatus.CREATED).body(response);
  }

  @GetMapping
  @Operation(summary = "List the shares the caller created for one item")
  public List<ShareDto> listOwn(
      @AuthenticationPrincipal AuthenticatedUser user,
      @RequestParam(name = "resourceType") ShareResourceType resourceType,
      @RequestParam(name = "resourceId") UUID resourceId) {
    return shareService.listOwn(AuthenticatedUser.require(user).id(), resourceType, resourceId);
  }

  @GetMapping("/received")
  @Operation(summary = "List the items shared with the caller")
  public SharedWithMeResponse received(
      @AuthenticationPrincipal AuthenticatedUser user,
      @RequestParam(name = "limit", required = false) Integer limit,
      @RequestParam(name = "cursor", required = false) String cursor) {
    return shareService.received(
        AuthenticatedUser.require(user).email(),
        PageRequest.of(limit, cursor, "createdAt", "desc", properties.drive()));
  }

  @DeleteMapping("/{shareId}")
  @Operation(summary = "Revoke a share the caller created")
  public ResponseEntity<Void> revoke(
      @AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID shareId) {
    shareService.revoke(AuthenticatedUser.require(user).id(), shareId);
    return ResponseEntity.noContent().build();
  }

  @GetMapping("/{token}")
  @Operation(summary = "Resolve a link to the item it shares")
  public SharedResourceDto resolve(@PathVariable String token) {
    return shareService.resolve(token);
  }

  @GetMapping("/{token}/children")
  @Operation(summary = "List a folder reached through a link")
  public FolderChildrenResponse linkChildren(
      @PathVariable String token,
      @RequestParam(name = "limit", required = false) Integer limit,
      @RequestParam(name = "cursor", required = false) String cursor,
      @RequestParam(name = "sort", required = false) String sort,
      @RequestParam(name = "order", required = false) String order) {
    return shareService.linkChildren(
        token, PageRequest.of(limit, cursor, sort, order, properties.drive()));
  }

  @GetMapping("/{token}/download")
  @Operation(summary = "Download the file a link points at")
  public DownloadDto linkDownload(@PathVariable String token) {
    return shareService.linkDownload(token, null);
  }

  @GetMapping("/{token}/files/{fileId}/download")
  @Operation(summary = "Download a file inside a folder reached through a link")
  public DownloadDto linkFolderFileDownload(
      @PathVariable String token, @PathVariable UUID fileId) {
    return shareService.linkDownload(token, fileId);
  }
}
