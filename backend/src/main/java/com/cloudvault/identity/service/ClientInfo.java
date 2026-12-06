package com.cloudvault.identity.service;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;

/** Best-effort client metadata stored with a session for the user's own security history. */
public record ClientInfo(String userAgent, String ipAddress) {

  private static final int MAX_USER_AGENT_LENGTH = 512;
  private static final int MAX_IP_LENGTH = 64;

  public static ClientInfo from(HttpServletRequest request) {
    return new ClientInfo(
        truncate(request.getHeader(HttpHeaders.USER_AGENT), MAX_USER_AGENT_LENGTH),
        truncate(request.getRemoteAddr(), MAX_IP_LENGTH));
  }

  private static String truncate(String value, int maxLength) {
    if (value == null) {
      return null;
    }
    return value.length() <= maxLength ? value : value.substring(0, maxLength);
  }
}
