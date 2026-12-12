package com.cloudvault.common;

import java.util.UUID;

/** Request paths as they may be written to a log: link tokens are replaced, everything else is not. */
public final class RequestPaths {

  private static final String SHARE_PREFIX = "/api/v1/shares/";
  private static final String REDACTED = "[redacted]";

  private RequestPaths() {}

  /**
   * Replaces the token in {@code /api/v1/shares/{token}} and the paths below it. A share id (a
   * UUID) is not a secret and is left alone, so revocations stay traceable.
   */
  public static String redact(String uri) {
    if (uri == null || !uri.startsWith(SHARE_PREFIX)) {
      return uri;
    }
    int start = SHARE_PREFIX.length();
    int end = uri.indexOf('/', start);
    String segment = end < 0 ? uri.substring(start) : uri.substring(start, end);
    // A share id is a UUID and "received" is a literal route; neither is a token. A real token is
    // 43 characters long, so it can never collide with either.
    if (segment.isEmpty() || "received".equals(segment) || isUuid(segment)) {
      return uri;
    }
    return uri.substring(0, start) + REDACTED + (end < 0 ? "" : uri.substring(end));
  }

  private static boolean isUuid(String value) {
    try {
      UUID.fromString(value);
      return true;
    } catch (IllegalArgumentException exception) {
      return false;
    }
  }
}
