package com.cloudvault.common;

import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Replaces Spring Boot's default error page so that failures raised outside the dispatcher (for
 * example in a servlet filter) are still returned as problem documents.
 */
@Hidden
@RestController
public class FallbackErrorController implements ErrorController {

  @RequestMapping("${server.error.path:${error.path:/error}}")
  public ResponseEntity<ProblemDetail> handleError(HttpServletRequest request) {
    HttpStatus status = resolveStatus(request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE));
    boolean clientError = status.is4xxClientError();
    ProblemDetail body = ProblemDetails.create(
        status,
        clientError ? "request_failed" : "internal_error",
        clientError ? "The request could not be processed." : "An unexpected error occurred.",
        request);
    return ResponseEntity.status(status)
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(body);
  }

  private static HttpStatus resolveStatus(Object attribute) {
    if (attribute instanceof Integer statusCode) {
      HttpStatus resolved = HttpStatus.resolve(statusCode);
      if (resolved != null) {
        return resolved;
      }
    }
    return HttpStatus.INTERNAL_SERVER_ERROR;
  }
}
