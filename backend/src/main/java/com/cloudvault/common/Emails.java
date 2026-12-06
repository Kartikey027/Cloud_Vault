package com.cloudvault.common;

import java.net.IDN;
import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Normalises and validates email addresses so that the same mailbox always maps to the same stored
 * value. The domain is converted to its ASCII (punycode) form, which keeps the database uniqueness
 * index consistent for internationalised domains.
 */
public final class Emails {

  public static final int MAX_LENGTH = 254;
  private static final int MAX_LOCAL_PART_LENGTH = 64;
  private static final Pattern DOMAIN = Pattern.compile(
      "[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+");

  private Emails() {}

  public static String normalize(String raw) {
    if (raw == null) {
      throw invalid();
    }
    String email = Normalizer.normalize(raw.trim(), Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    if (email.isEmpty()) {
      throw invalid();
    }
    if (email.length() > MAX_LENGTH) {
      throw ApiException.validation(
          "email", "Email must be at most " + MAX_LENGTH + " characters.");
    }

    int at = email.lastIndexOf('@');
    if (at <= 0 || at == email.length() - 1) {
      throw invalid();
    }
    String localPart = email.substring(0, at);
    String domain = email.substring(at + 1);
    if (localPart.length() > MAX_LOCAL_PART_LENGTH
        || localPart.codePoints().anyMatch(codePoint -> codePoint <= 0x20 || codePoint == 0x7F || codePoint == '@')) {
      throw invalid();
    }

    String asciiDomain;
    try {
      asciiDomain = IDN.toASCII(domain, IDN.ALLOW_UNASSIGNED);
    } catch (IllegalArgumentException exception) {
      throw invalid();
    }
    if (!DOMAIN.matcher(asciiDomain).matches()) {
      throw invalid();
    }
    return localPart + "@" + asciiDomain;
  }

  private static ApiException invalid() {
    return ApiException.validation("email", "Email must be a valid email address.");
  }
}
