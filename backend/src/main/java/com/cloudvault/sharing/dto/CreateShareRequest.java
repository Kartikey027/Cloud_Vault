package com.cloudvault.sharing.dto;

import com.cloudvault.sharing.domain.SharePermission;
import com.cloudvault.sharing.domain.ShareResourceType;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.UUID;

/**
 * Create a share. With {@code recipientEmail} the share is with that user; without it a link share
 * is created and the token is returned once. {@code expiresAt} omitted means the default for the
 * kind of share (never for a user share, {@code cloudvault.share.default-link-ttl} for a link).
 */
public record CreateShareRequest(
    @NotNull(message = "Resource type is required.") ShareResourceType resourceType,
    @NotNull(message = "Resource id is required.") UUID resourceId,
    String recipientEmail,
    @NotNull(message = "Permission is required.") SharePermission permission,
    Instant expiresAt) {}
