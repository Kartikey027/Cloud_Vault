package com.cloudvault.identity.web;

import com.cloudvault.common.ApiException;
import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.identity.dto.AuthResponse;
import com.cloudvault.identity.dto.LoginRequest;
import com.cloudvault.identity.dto.MeResponse;
import com.cloudvault.identity.dto.RegisterRequest;
import com.cloudvault.identity.service.AuthResult;
import com.cloudvault.identity.service.AuthService;
import com.cloudvault.identity.service.ClientInfo;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.time.Duration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Authentication")
public class AuthController {

  private final AuthService authService;
  private final CloudVaultProperties properties;

  public AuthController(AuthService authService, CloudVaultProperties properties) {
    this.authService = authService;
    this.properties = properties;
  }

  @PostMapping("/register")
  @SecurityRequirements
  public ResponseEntity<MeResponse> register(@Valid @RequestBody RegisterRequest request) {
    return ResponseEntity.status(HttpStatus.CREATED).body(authService.register(request));
  }

  @PostMapping("/login")
  @SecurityRequirements
  public ResponseEntity<AuthResponse> login(
      @Valid @RequestBody LoginRequest request,
      HttpServletRequest httpRequest,
      HttpServletResponse httpResponse) {
    AuthResult result = authService.login(request, ClientInfo.from(httpRequest));
    writeRefreshCookie(httpResponse, result.refreshToken());
    return ResponseEntity.ok(result.response());
  }

  @PostMapping("/refresh")
  @SecurityRequirements
  public ResponseEntity<AuthResponse> refresh(
      HttpServletRequest httpRequest, HttpServletResponse httpResponse) {
    AuthResult result;
    try {
      result = authService.refresh(readRefreshCookie(httpRequest), ClientInfo.from(httpRequest));
    } catch (ApiException exception) {
      // A rejected token must not be retried by the browser.
      clearRefreshCookie(httpResponse);
      throw exception;
    }
    writeRefreshCookie(httpResponse, result.refreshToken());
    return ResponseEntity.ok(result.response());
  }

  @PostMapping("/logout")
  @SecurityRequirements
  public ResponseEntity<Void> logout(
      HttpServletRequest httpRequest, HttpServletResponse httpResponse) {
    authService.logout(readRefreshCookie(httpRequest));
    clearRefreshCookie(httpResponse);
    return ResponseEntity.noContent().build();
  }

  private String readRefreshCookie(HttpServletRequest request) {
    Cookie[] cookies = request.getCookies();
    if (cookies == null) {
      return null;
    }
    String name = properties.security().refreshCookie().name();
    for (Cookie cookie : cookies) {
      if (name.equals(cookie.getName())) {
        return cookie.getValue();
      }
    }
    return null;
  }

  private void writeRefreshCookie(HttpServletResponse response, String token) {
    response.addHeader(HttpHeaders.SET_COOKIE, refreshCookie(token, properties.security().refreshCookie().ttl()).toString());
  }

  private void clearRefreshCookie(HttpServletResponse response) {
    response.addHeader(HttpHeaders.SET_COOKIE, refreshCookie("", Duration.ZERO).toString());
  }

  private ResponseCookie refreshCookie(String value, Duration maxAge) {
    CloudVaultProperties.RefreshCookie config = properties.security().refreshCookie();
    return ResponseCookie.from(config.name(), value)
        .httpOnly(true)
        .secure(config.secure())
        .path(config.path())
        .sameSite(config.sameSite())
        .maxAge(maxAge)
        .build();
  }
}
