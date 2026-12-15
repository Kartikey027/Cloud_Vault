package com.cloudvault.common;

import java.util.List;
import org.springframework.http.HttpStatus;

/**
 * The single exception type services throw for expected failures. It carries the HTTP status, a
 * stable machine-readable {@code code} and, for validation problems, the offending fields.
 */
public class ApiException extends RuntimeException {

  private final HttpStatus status;
  private final String code;
  private final List<FieldErrorDto> errors;
  private final Long retryAfterSeconds;

  public ApiException(HttpStatus status, String code, String detail) {
    this(status, code, detail, List.of(), null);
  }

  public ApiException(HttpStatus status, String code, String detail, List<FieldErrorDto> errors) {
    this(status, code, detail, errors, null);
  }

  private ApiException(
      HttpStatus status,
      String code,
      String detail,
      List<FieldErrorDto> errors,
      Long retryAfterSeconds) {
    super(detail);
    this.status = status;
    this.code = code;
    this.errors = List.copyOf(errors);
    this.retryAfterSeconds = retryAfterSeconds;
  }

  public HttpStatus getStatus() {
    return status;
  }

  public String getCode() {
    return code;
  }

  public List<FieldErrorDto> getErrors() {
    return errors;
  }

  /** Seconds to put in the {@code Retry-After} header, or {@code null} when there are none. */
  public Long getRetryAfterSeconds() {
    return retryAfterSeconds;
  }

  public static ApiException validation(String field, String message) {
    return new ApiException(
        HttpStatus.BAD_REQUEST,
        "validation_error",
        "Request validation failed.",
        List.of(new FieldErrorDto(field, message)));
  }

  public static ApiException badRequest(String code, String detail) {
    return new ApiException(HttpStatus.BAD_REQUEST, code, detail);
  }

  public static ApiException unauthorized(String code, String detail) {
    return new ApiException(HttpStatus.UNAUTHORIZED, code, detail);
  }

  public static ApiException forbidden(String code, String detail) {
    return new ApiException(HttpStatus.FORBIDDEN, code, detail);
  }

  /** A refusal that tells the caller when to come back through the {@code Retry-After} header. */
  public static ApiException tooManyRequests(String code, String detail, long retryAfterSeconds) {
    return new ApiException(
        HttpStatus.TOO_MANY_REQUESTS, code, detail, List.of(), retryAfterSeconds);
  }

  public static ApiException notFound(String detail) {
    return new ApiException(HttpStatus.NOT_FOUND, "not_found", detail);
  }

  public static ApiException conflict(String code, String detail) {
    return new ApiException(HttpStatus.CONFLICT, code, detail);
  }
}
