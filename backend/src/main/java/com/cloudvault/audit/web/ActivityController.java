package com.cloudvault.audit.web;

import com.cloudvault.audit.dto.ActivityPage;
import com.cloudvault.audit.service.ActivityService;
import com.cloudvault.identity.security.AuthenticatedUser;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/activity")
@Tag(name = "Activity")
public class ActivityController {

  private final ActivityService activityService;

  public ActivityController(ActivityService activityService) {
    this.activityService = activityService;
  }

  @GetMapping
  public ActivityPage activity(
      @AuthenticationPrincipal AuthenticatedUser user,
      @RequestParam(name = "limit", required = false) Integer limit,
      @RequestParam(name = "cursor", required = false) String cursor) {
    return activityService.list(AuthenticatedUser.require(user).id(), limit, cursor);
  }
}
