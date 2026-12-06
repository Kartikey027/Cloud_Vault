package com.cloudvault.identity.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
    // Address format is validated on the normalised value by Emails.normalize.
    @NotBlank @Size(max = 254) String email,
    // The real policy (length and byte limit) lives in PasswordPolicy.
    @NotBlank @Size(max = 256) String password,
    @Size(max = 120) String displayName) {}
