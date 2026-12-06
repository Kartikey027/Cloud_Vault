package com.cloudvault.identity.service;

import com.cloudvault.identity.dto.AuthResponse;

/** The response body plus the raw refresh token that must be placed in the HttpOnly cookie. */
public record AuthResult(AuthResponse response, String refreshToken) {}
