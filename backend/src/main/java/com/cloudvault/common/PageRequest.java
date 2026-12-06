package com.cloudvault.common;

import com.cloudvault.config.CloudVaultProperties;

/** Validated listing parameters: page size, sort and the optional cursor to continue from. */
public record PageRequest(int limit, SortField sort, SortOrder order, PageCursor cursor) {

  public static PageRequest of(
      Integer limit,
      String cursor,
      String sort,
      String order,
      CloudVaultProperties.Drive config) {
    return new PageRequest(
        resolveLimit(limit, config),
        SortField.parseParameter(sort, SortField.NAME),
        SortOrder.parseParameter(order, SortOrder.ASC),
        cursor == null || cursor.isBlank() ? null : PageCursor.decode(cursor));
  }

  private static int resolveLimit(Integer raw, CloudVaultProperties.Drive config) {
    if (raw == null) {
      return config.defaultPageSize();
    }
    if (raw < 1) {
      throw ApiException.validation("limit", "Limit must be at least 1.");
    }
    // Capped rather than rejected: a client asking for more simply gets the maximum page.
    return Math.min(raw, config.maxPageSize());
  }
}
