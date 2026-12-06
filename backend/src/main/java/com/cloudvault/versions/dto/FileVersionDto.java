package com.cloudvault.versions.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * One immutable version of a file. {@code current} says whether it is the version a download
 * returns; the object key is deliberately absent, like everywhere else.
 */
public record FileVersionDto(
    UUID id,
    int versionNumber,
    long sizeBytes,
    String sha256,
    String contentType,
    Instant createdAt,
    boolean current) {}
