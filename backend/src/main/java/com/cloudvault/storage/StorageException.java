package com.cloudvault.storage;

/** The object store could not satisfy a request. Never carries endpoint or credential details. */
public class StorageException extends RuntimeException {

  public StorageException(String message) {
    super(message);
  }

  public StorageException(String message, Throwable cause) {
    super(message, cause);
  }
}
