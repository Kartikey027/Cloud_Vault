package com.cloudvault.sharing.dto;

import java.util.List;

/** A page of shares addressed to the caller, newest first. */
public record SharedWithMeResponse(List<ReceivedShareDto> items, String nextCursor) {}
