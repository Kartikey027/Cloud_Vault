package com.cloudvault.drive.service;

import com.cloudvault.common.ApiException;

/** Which kind of item a recycle-bin listing returns. */
public enum TrashType {
  ALL,
  FOLDER,
  FILE;

  public static TrashType parseParameter(String raw) {
    if (raw == null || raw.isBlank()) {
      return ALL;
    }
    for (TrashType type : values()) {
      if (type.name().equals(raw)) {
        return type;
      }
    }
    throw ApiException.badRequest(
        "invalid_parameter", "Parameter 'type' must be one of: ALL, FOLDER, FILE.");
  }
}
