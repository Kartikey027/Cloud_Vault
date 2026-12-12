package com.cloudvault.sharing.service;

import com.cloudvault.common.Hashes;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.regex.Pattern;

/**
 * Link tokens. A token is 256 bits from a cryptographically strong generator, encoded as 43
 * URL-safe characters, and is shown to the creator exactly once. Only its SHA-256 is stored, so
 * the database never contains a working link (ADR-009).
 */
public final class ShareTokens {

  /** Length of the Base64URL encoding of 32 bytes without padding. */
  public static final int TOKEN_LENGTH = 43;

  private static final int TOKEN_BYTES = 32;
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final Pattern WELL_FORMED = Pattern.compile("[A-Za-z0-9_-]{" + TOKEN_LENGTH + "}");

  private ShareTokens() {}

  public static String generate() {
    byte[] bytes = new byte[TOKEN_BYTES];
    RANDOM.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  public static String hash(String token) {
    return Hashes.sha256Hex(token);
  }

  /** Rejects anything that cannot be a token before the database is consulted. */
  public static boolean isWellFormed(String token) {
    return token != null && WELL_FORMED.matcher(token).matches();
  }
}
