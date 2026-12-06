package com.cloudvault.common;

import java.text.Normalizer;
import java.util.Locale;

/**
 * Folder and file name rules (ADR-002): trimmed, NFC-normalised, 1..maxLength characters, no path
 * separators or control characters, and not made up only of dots.
 */
public final class Names {

  private Names() {}

  /**
   * @param field the request field name, used in validation errors
   * @param label the human-readable field label used in messages
   */
  public static String normalize(String raw, String field, String label, int maxLength) {
    if (raw == null) {
      throw ApiException.validation(field, label + " is required.");
    }
    String name = Normalizer.normalize(raw.trim(), Normalizer.Form.NFC);
    if (name.isEmpty()) {
      throw ApiException.validation(field, label + " must not be blank.");
    }
    if (name.length() > maxLength) {
      throw ApiException.validation(
          field, label + " must be at most " + maxLength + " characters.");
    }
    if (name.indexOf('/') >= 0 || name.indexOf('\\') >= 0) {
      throw ApiException.validation(field, label + " must not contain '/' or '\\'.");
    }
    if (name.codePoints().anyMatch(Character::isISOControl)) {
      throw ApiException.validation(field, label + " must not contain control characters.");
    }
    if (name.chars().allMatch(character -> character == '.')) {
      throw ApiException.validation(field, label + " must not consist only of dots.");
    }
    return name;
  }

  /** The lower-cased form that drives uniqueness, search and ordering. */
  public static String normalized(String name) {
    return name.toLowerCase(Locale.ROOT);
  }
}
