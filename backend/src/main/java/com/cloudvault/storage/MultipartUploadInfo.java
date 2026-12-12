package com.cloudvault.storage;

import java.time.Instant;

/** One multipart upload that was started and has neither been completed nor aborted. */
public record MultipartUploadInfo(String key, String uploadId, Instant initiated) {}
