package com.cloudvault.drive.dto;

import java.util.List;

/** The contents of one folder: folders first, then files, followed by the cursor for the next page. */
public record FolderChildrenResponse(
    FolderDto folder, List<DriveItemDto> items, String nextCursor) {}
