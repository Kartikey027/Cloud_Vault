package com.cloudvault.identity.service;

import com.cloudvault.common.ApiException;
import java.nio.charset.StandardCharsets;

/**
 * Password rules for registration. Length is the only composition rule; BCrypt silently ignores
 * everything past 72 bytes, so the limit is enforced explicitly.
 */
public final class PasswordPolicy {

  public static final int MIN_LENGTH = 12;
  public static final int MAX_BYTES = 72;

  private PasswordPolicy() {}

  public static void validate(String password) {
    if (password == null || password.isBlank()) {
      throw ApiException.validation("password", "Password is required.");
    }
    if (password.length() < MIN_LENGTH) {
      throw ApiException.validation(
          "password", "Password must be at least " + MIN_LENGTH + " characters long.");
    }
    if (password.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
      throw ApiException.validation(
          "password", "Password must not exceed " + MAX_BYTES + " bytes when encoded as UTF-8.");
    }
  }

  public static boolean isWithinBcryptLimit(String password) {
    return password != null && password.getBytes(StandardCharsets.UTF_8).length <= MAX_BYTES;
  }
}
