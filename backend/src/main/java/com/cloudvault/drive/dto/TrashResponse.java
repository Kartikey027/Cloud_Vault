package com.cloudvault.drive.dto;

import java.util.List;

/** A page of the recycle bin, most recently deleted first. */
public record TrashResponse(List<TrashItemDto> items, String nextCursor) {}
