package com.cloudvault.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * All application configuration lives under the {@code cloudvault.*} namespace and is validated at
 * start-up, so a missing or nonsensical value fails fast instead of at the first request.
 */
@Validated
@ConfigurationProperties(prefix = "cloudvault")
public record CloudVaultProperties(
    @NotNull @Valid Security security,
    @NotNull @Valid Quota quota,
    @NotNull @Valid Drive drive) {

  public record Security(
      @NotNull @Valid Jwt jwt,
      @NotNull @Valid RefreshCookie refreshCookie,
      @NotNull @Valid Cors cors) {}

  public record Jwt(
      @NotBlank String secret,
      @NotBlank String issuer,
      @NotNull Duration accessTokenTtl) {}

  public record RefreshCookie(
      @NotBlank String name,
      @NotBlank String path,
      boolean secure,
      @NotBlank String sameSite,
      @NotNull Duration ttl) {}

  public record Cors(List<String> allowedOrigins) {}

  public record Quota(@Positive long defaultBytes) {}

  public record Drive(
      @Positive int defaultPageSize,
      @Positive int maxPageSize,
      @Positive int maxNameLength,
      @Positive int maxSearchLength) {}
}
