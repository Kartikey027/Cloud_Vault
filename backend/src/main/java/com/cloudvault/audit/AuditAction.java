package com.cloudvault.audit;

/** Actions recorded in the audit log. Values are stored as strings and must never be renamed. */
public enum AuditAction {
  AUTH_REGISTER,
  AUTH_LOGIN,
  AUTH_LOGOUT,
  AUTH_REFRESH,
  AUTH_REFRESH_REUSE_DETECTED,
  FOLDER_CREATED,
  FOLDER_RENAMED,
  FOLDER_MOVED,
  FOLDER_DELETED,
  FILE_RENAMED,
  FILE_MOVED,
  FILE_DELETED,
  UPLOAD_STARTED,
  UPLOAD_ABORTED,
  UPLOAD_EXPIRED,
  UPLOAD_FAILED,
  FILE_UPLOADED,
  SHARE_CREATED,
  SHARE_REVOKED
}
