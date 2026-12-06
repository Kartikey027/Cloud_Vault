package com.cloudvault.common;

public enum SortField {
  NAME("name"),
  CREATED_AT("createdAt"),
  // Fixed orders of listings that take no sort parameter (the recycle bin and a file's version
  // history). A cursor still names the order it continues, so decoding has to know the values;
  // the sort request parameter of a drive listing accepts neither.
  DELETED_AT("deletedAt"),
  VERSION_NUMBER("versionNumber");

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

  /** Used for the {@code sort} request parameter of listings, which offer name and creation time. */
  public static SortField parseParameter(String raw, SortField fallback) {
    if (raw == null || raw.isBlank()) {
      return fallback;
    }
    if (NAME.wire.equals(raw) || CREATED_AT.wire.equals(raw)) {
      return fromWire(raw);
    }
    throw ApiException.badRequest(
        "invalid_parameter", "Parameter 'sort' must be one of: name, createdAt.");
  }
}
