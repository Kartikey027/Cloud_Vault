package com.cloudvault.storage;

/** The requested object, part or multipart upload does not exist. */
public class ObjectNotFoundException extends StorageException {

  private final String key;

  public ObjectNotFoundException(String key) {
    super("Object not found: " + key);
    this.key = key;
  }

  public String getKey() {
    return key;
  }
}
