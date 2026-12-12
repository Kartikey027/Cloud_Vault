package com.cloudvault.drive.web;

import com.cloudvault.common.PageRequest;
import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.drive.dto.ItemPageResponse;
import com.cloudvault.drive.service.DriveListingService;
import com.cloudvault.drive.service.SearchType;
import com.cloudvault.identity.security.AuthenticatedUser;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/search")
@Tag(name = "Drive")
public class SearchController {

  private final DriveListingService listingService;
  private final CloudVaultProperties properties;

  public SearchController(DriveListingService listingService, CloudVaultProperties properties) {
    this.listingService = listingService;
    this.properties = properties;
  }

  @GetMapping
  public ItemPageResponse search(
      @AuthenticationPrincipal AuthenticatedUser user,
      @RequestParam(name = "q") String query,
      @RequestParam(name = "type", required = false) String type,
      @RequestParam(name = "limit", required = false) Integer limit,
      @RequestParam(name = "cursor", required = false) String cursor,
      @RequestParam(name = "sort", required = false) String sort,
      @RequestParam(name = "order", required = false) String order) {
    AuthenticatedUser caller = AuthenticatedUser.require(user);
    return listingService.search(
        caller.id(),
        caller.email(),
        query,
        SearchType.parseParameter(type),
        PageRequest.of(limit, cursor, sort, order, properties.drive()));
  }
}
