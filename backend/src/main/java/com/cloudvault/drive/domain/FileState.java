package com.cloudvault.drive.domain;

/**
 * File lifecycle. Phase 5 extends this with the states of the upload pipeline and widens the
 * database check constraint in its own migration.
 */
public enum FileState {
  ACTIVE,
  UPLOADING
}
