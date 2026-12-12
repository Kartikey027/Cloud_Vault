package com.cloudvault.drive.dto;

import com.cloudvault.versions.dto.FileVersionDto;
import java.util.List;

/** A page of a file's version history, newest first. */
public record VersionPageResponse(List<FileVersionDto> items, String nextCursor) {}
