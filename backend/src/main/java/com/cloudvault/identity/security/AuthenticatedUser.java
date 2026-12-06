package com.cloudvault.identity.security;

import com.cloudvault.common.ApiException;
import java.util.UUID;

/** The authenticated caller, resolved from the access token and the user record. */
public record AuthenticatedUser(UUID id, String email, String displayName) {

  /** Guards against a null principal so no controller can accidentally act as "no user". */
  public static AuthenticatedUser require(AuthenticatedUser user) {
    if (user == null) {
      throw ApiException.unauthorized(
          "unauthorized", "Authentication is required to access this resource.");
    }
    return user;
  }
}
