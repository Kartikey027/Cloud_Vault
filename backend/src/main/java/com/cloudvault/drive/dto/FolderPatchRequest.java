package com.cloudvault.drive.dto;

import tools.jackson.databind.JsonNode;

/**
 * Rename and/or move. A field that is absent leaves the value unchanged; {@code "parentId": null}
 * moves the folder to the drive root. The fields are read as raw JSON so "absent" and "null" stay
 * distinguishable (ADR-003).
 */
public record FolderPatchRequest(JsonNode name, JsonNode parentId) {}
