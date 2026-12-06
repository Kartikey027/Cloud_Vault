package com.cloudvault.cache;

import com.cloudvault.common.Hashes;
import com.cloudvault.common.PageRequest;
import java.util.UUID;

/**
 * Redis key layout for the metadata cache.
 *
 * <pre>
 * cv:cache:gen:{ownerId}                               generation counter (INCR on every mutation)
 * cv:cache:listing:{ownerId}:{generation}:{hash}       one cached listing or search page
 * </pre>
 *
 * A listing key carries the owner's generation, so bumping the counter makes every cached page of
 * that owner unreachable at once — no key scans, no forgotten keys. An owner with no counter yet
 * is at generation 0; the first {@code INCR} makes it 1, so that first bump is not a no-op.
 */
public final class CacheKeys {

  private static final String PREFIX = "cv:cache:";

  private CacheKeys() {}

  public static String generation(UUID ownerId) {
    return PREFIX + "gen:" + ownerId;
  }

  /** Every parameter that changes the result is part of the key; the owner id keeps users apart. */
  public static String listing(UUID ownerId, long generation, String scope, PageRequest page) {
    String parameters = scope + '|' + page.sort() + '|' + page.order() + '|' + page.limit() + '|'
        + (page.cursor() == null ? "" : page.cursor());
    return PREFIX + "listing:" + ownerId + ':' + generation + ':'
        + Hashes.sha256Hex(parameters).substring(0, 32);
  }
}
