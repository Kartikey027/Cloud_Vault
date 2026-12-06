package com.cloudvault.common;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

/** Builds RFC 9457 problem documents so every error response has the same shape. */
public final class ProblemDetails {

  private ProblemDetails() {}

  public static ProblemDetail create(
      HttpStatus status, String code, String detail, HttpServletRequest request) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
    problem.setTitle(status.getReasonPhrase());
    problem.setType(URI.create("urn:cloudvault:error:" + code));
    problem.setProperty("code", code);
    problem.setProperty("timestamp", Instant.now().toString());
    if (request != null) {
      Object requestId = request.getAttribute(RequestIdFilter.REQUEST_ID_ATTRIBUTE);
      if (requestId != null) {
        problem.setProperty("requestId", requestId.toString());
      }
      String uri = request.getRequestURI();
      if (uri != null) {
        try {
          problem.setInstance(URI.create(uri));
        } catch (IllegalArgumentException ignored) {
          // A request URI that is not a valid URI reference simply leaves `instance` unset.
        }
      }
    }
    return problem;
  }
}
