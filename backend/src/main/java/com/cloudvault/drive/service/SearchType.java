package com.cloudvault.drive.service;

import com.cloudvault.common.ApiException;

public enum SearchType {
  ALL,
  FOLDER,
  FILE;

  public static SearchType parseParameter(String raw) {
    if (raw == null || raw.isBlank()) {
      return ALL;
    }
    for (SearchType type : values()) {
      if (type.name().equals(raw)) {
        return type;
      }
    }
    throw ApiException.badRequest(
        "invalid_parameter", "Parameter 'type' must be one of: ALL, FOLDER, FILE.");
  }
}
