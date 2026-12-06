package com.cloudvault.drive.dto;

import java.net.URI;
import java.time.Instant;
import java.util.UUID;

/** A short-lived download URL for one version of one file, issued after authorisation. */
public record DownloadDto(
    UUID fileId,
    UUID versionId,
    String fileName,
    long size,
    String contentType,
    URI url,
    Instant expiresAt) {}
