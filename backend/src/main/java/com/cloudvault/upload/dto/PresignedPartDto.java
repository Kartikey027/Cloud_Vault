package com.cloudvault.upload.dto;

import java.net.URI;
import java.time.Instant;

/**
 * A short-lived URL that allows exactly one {@code PUT} of one part of one upload. The client sends
 * the bytes straight to the object store; the application never sees them.
 */
public record PresignedPartDto(int partNumber, long size, URI url, Instant expiresAt) {}
