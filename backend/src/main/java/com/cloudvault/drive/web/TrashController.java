package com.cloudvault.drive.web;

import com.cloudvault.common.PageRequest;
import com.cloudvault.common.SortField;
import com.cloudvault.common.SortOrder;
import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.drive.dto.TrashResponse;
import com.cloudvault.drive.service.TrashService;
import com.cloudvault.drive.service.TrashType;
import com.cloudvault.identity.security.AuthenticatedUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The caller's recycle bin: what was deleted and can still be restored. */
@RestController
@RequestMapping("/api/v1/trash")
@Tag(name = "Drive")
public class TrashController {

  private final TrashService trashService;
  private final CloudVaultProperties properties;

  public TrashController(TrashService trashService, CloudVaultProperties properties) {
    this.trashService = trashService;
    this.properties = properties;
  }

  @GetMapping
  @Operation(summary = "List the recycle bin, most recently deleted first")
  public TrashResponse list(
      @AuthenticationPrincipal AuthenticatedUser user,
      @RequestParam(name = "type", required = false) String type,
      @RequestParam(name = "limit", required = false) Integer limit,
      @RequestParam(name = "cursor", required = false) String cursor) {
    return trashService.list(
        AuthenticatedUser.require(user).id(),
        TrashType.parseParameter(type),
        PageRequest.fixed(
            limit, cursor, SortField.DELETED_AT, SortOrder.DESC, properties.drive()));
  }
}
