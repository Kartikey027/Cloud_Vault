package com.cloudvault.identity.web;

import com.cloudvault.common.ApiException;
import com.cloudvault.identity.dto.MeResponse;
import com.cloudvault.identity.security.AuthenticatedUser;
import com.cloudvault.identity.service.ProfileService;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/me")
@Tag(name = "Profile")
public class MeController {

  private final ProfileService profileService;

  public MeController(ProfileService profileService) {
    this.profileService = profileService;
  }

  @GetMapping
  public MeResponse me(@AuthenticationPrincipal AuthenticatedUser user) {
    if (user == null) {
      throw ApiException.unauthorized("unauthorized", "Authentication is required to access this resource.");
    }
    return profileService.getProfile(user.id());
  }
}
