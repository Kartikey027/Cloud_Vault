package com.cloudvault.audit.dto;

import java.util.List;

/** The caller's own activity, newest first. */
public record ActivityPage(List<ActivityDto> items, String nextCursor) {}
