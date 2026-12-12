package com.cloudvault.sharing.domain;

/**
 * What a share lets the recipient do. Shares are read-only: no level grants a mutation of the
 * owner's item (ADR-009).
 *
 * <ul>
 *   <li>{@code VIEW} — read the item's metadata and, for a folder, list what is inside it.
 *   <li>{@code DOWNLOAD} — everything {@code VIEW} allows, plus fetching the content.
 * </ul>
 */
public enum SharePermission {
  VIEW,
  DOWNLOAD;

  /** True when this permission grants everything {@code required} grants. */
  public boolean includes(SharePermission required) {
    return this == DOWNLOAD || required == VIEW;
  }
}
