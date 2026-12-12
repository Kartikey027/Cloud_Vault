package com.cloudvault.sharing.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * What a link resolves to. {@code size} and {@code contentType} are set for files that have an
 * uploaded version and are null otherwise.
 */
public record SharedResourceDto(
    UUID shareId,
    String resourceType,
    UUID resourceId,
    String name,
    String permission,
    Instant expiresAt,
    String ownerDisplayName,
    Long size,
    String contentType) {}
