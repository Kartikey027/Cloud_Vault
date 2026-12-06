package com.cloudvault.drive.dto;

import java.util.List;

/** A page of search results. */
public record ItemPageResponse(List<DriveItemDto> items, String nextCursor) {}
