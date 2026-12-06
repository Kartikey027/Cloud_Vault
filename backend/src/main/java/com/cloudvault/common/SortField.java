package com.cloudvault.common;

public enum SortField {
  NAME("name"),
  CREATED_AT("createdAt");

  private final String wire;

  SortField(String wire) {
    this.wire = wire;
  }

  public String wire() {
    return wire;
  }

  /** Used when decoding a cursor: an unknown value is a malformed cursor. */
  public static SortField fromWire(String value) {
    for (SortField field : values()) {
      if (field.wire.equals(value)) {
        return field;
      }
    }
    throw new IllegalArgumentException("Unknown sort field: " + value);
  }

  /** Used for the {@code sort} request parameter. */
  public static SortField parseParameter(String raw, SortField fallback) {
    if (raw == null || raw.isBlank()) {
      return fallback;
    }
    try {
      return fromWire(raw);
    } catch (IllegalArgumentException exception) {
      throw ApiException.badRequest(
          "invalid_parameter", "Parameter 'sort' must be one of: name, createdAt.");
    }
  }
}
