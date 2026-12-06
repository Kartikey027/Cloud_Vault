package com.cloudvault.common;

public enum SortOrder {
  ASC("asc"),
  DESC("desc");

  private final String wire;

  SortOrder(String wire) {
    this.wire = wire;
  }

  public String wire() {
    return wire;
  }

  /** Used when decoding a cursor: an unknown value is a malformed cursor. */
  public static SortOrder fromWire(String value) {
    for (SortOrder order : values()) {
      if (order.wire.equals(value)) {
        return order;
      }
    }
    throw new IllegalArgumentException("Unknown sort order: " + value);
  }

  /** Used for the {@code order} request parameter. */
  public static SortOrder parseParameter(String raw, SortOrder fallback) {
    if (raw == null || raw.isBlank()) {
      return fallback;
    }
    try {
      return fromWire(raw);
    } catch (IllegalArgumentException exception) {
      throw ApiException.badRequest("invalid_parameter", "Parameter 'order' must be one of: asc, desc.");
    }
  }
}
