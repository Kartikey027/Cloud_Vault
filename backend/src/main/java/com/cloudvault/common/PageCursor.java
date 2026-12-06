package com.cloudvault.common;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

/**
 * Opaque keyset cursor (ADR-003): {@code version | scope | sort | order | rank | id | key},
 * Base64URL-encoded.
 *
 * <p>The cursor is not a secret and carries no authorisation: every page is authorised on its own.
 * {@code scope} binds it to one listing, {@code rank} says which part of the stream it continues
 * (0 = folders, 1 = files), and {@code id} + {@code key} are the last row of the previous page.
 */
public record PageCursor(
    String scope, SortField sort, SortOrder order, int rank, UUID id, String key) {

  public static final String VERSION = "v1";
  public static final int MAX_ENCODED_LENGTH = 2048;

  private static final int PART_COUNT = 7;

  public String encode() {
    String payload = String.join(
        "|",
        VERSION,
        escape(scope),
        sort.wire(),
        order.wire(),
        Integer.toString(rank),
        id.toString(),
        escape(key));
    return Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8));
  }

  public static PageCursor decode(String encoded) {
    if (encoded == null || encoded.isBlank() || encoded.length() > MAX_ENCODED_LENGTH) {
      throw invalid();
    }
    String payload;
    try {
      payload = new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
    } catch (IllegalArgumentException exception) {
      throw invalid();
    }
    String[] parts = payload.split("\\|", -1);
    if (parts.length != PART_COUNT || !VERSION.equals(parts[0])) {
      throw invalid();
    }
    try {
      PageCursor cursor = new PageCursor(
          unescape(parts[1]),
          SortField.fromWire(parts[2]),
          SortOrder.fromWire(parts[3]),
          Integer.parseInt(parts[4]),
          UUID.fromString(parts[5]),
          unescape(parts[6]));
      cursor.requireUsableKey();
      return cursor;
    } catch (RuntimeException exception) {
      throw invalid();
    }
  }

  /**
   * The key is the value the listing continues from, so it has to be of the kind the sort
   * implies: a timestamp, a version number, or any text for a name. A cursor that carries the
   * wrong kind is malformed, not an error that surfaces later inside a query.
   */
  private void requireUsableKey() {
    switch (sort) {
      case CREATED_AT, DELETED_AT -> Instant.parse(key);
      case VERSION_NUMBER -> Integer.parseInt(key);
      case NAME -> {
        // Any text is a possible name.
      }
    }
  }

  /** Rejects a cursor that was issued for a different listing or with different sort parameters. */
  public void requireMatching(String expectedScope, SortField expectedSort, SortOrder expectedOrder) {
    if (!scope.equals(expectedScope) || sort != expectedSort || order != expectedOrder) {
      throw invalid();
    }
  }

  private static String escape(String value) {
    return value.replace("%", "%25").replace("|", "%7C");
  }

  private static String unescape(String value) {
    return value.replace("%7C", "|").replace("%25", "%");
  }

  /** The error every cursor rejection uses, so services can raise it for their own checks. */
  public static ApiException invalidCursor() {
    return new ApiException(
        org.springframework.http.HttpStatus.BAD_REQUEST,
        "invalid_cursor",
        "The pagination cursor is malformed or belongs to a different listing.");
  }

  private static ApiException invalid() {
    return invalidCursor();
  }
}
