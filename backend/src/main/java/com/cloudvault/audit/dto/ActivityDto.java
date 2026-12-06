package com.cloudvault.audit.dto;

import java.time.Instant;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

public record ActivityDto(
    UUID id,
    String action,
    String resourceType,
    UUID resourceId,
    JsonNode metadata,
    Instant createdAt) {}
