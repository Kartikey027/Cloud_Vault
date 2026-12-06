package com.cloudvault.storage;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Object keys are random and opaque. A user's file name never becomes part of a key, so names can
 * change freely and cannot leak through storage paths or logs.
 */
public final class ObjectKeys {

  private static final String PREFIX = "objects/";
  private static final Pattern KEY = Pattern.compile("objects/[0-9a-fA-F-]{36}");

  private ObjectKeys() {}

  public static String random() {
    return PREFIX + UUID.randomUUID();
  }

  public static boolean isValid(String key) {
    return key != null && KEY.matcher(key).matches();
  }
}
