package com.cloudvault.identity.dto;

/** Returned by sign-in and refresh. The refresh token itself is only ever sent as a cookie. */
public record AuthResponse(
    String accessToken,
    String tokenType,
    long expiresIn,
    UserSummary user) {}
