package com.cloudvault.identity.security;

import com.cloudvault.common.Hashes;
import java.security.SecureRandom;
import java.util.Base64;

/** Generates opaque refresh tokens and hashes them for storage. */
public final class TokenHasher {

  private static final SecureRandom RANDOM = new SecureRandom();
  private static final int TOKEN_BYTES = 32;

  private TokenHasher() {}

  public static String randomToken() {
    byte[] bytes = new byte[TOKEN_BYTES];
    RANDOM.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  public static String sha256Hex(String token) {
    return Hashes.sha256Hex(token);
  }
}
