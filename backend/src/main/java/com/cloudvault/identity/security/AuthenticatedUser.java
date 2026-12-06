package com.cloudvault.identity.security;

import java.util.UUID;

/** The authenticated caller, resolved from the access token and the user record. */
public record AuthenticatedUser(UUID id, String email, String displayName) {}
