package com.cloudvault.common;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/** Translates every exception that reaches the dispatcher into a problem document. */
@RestControllerAdvice
public class GlobalExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

  @ExceptionHandler(ApiException.class)
  public ProblemDetail handleApiException(
      ApiException exception, HttpServletRequest request, HttpServletResponse response) {
    if (exception.getRetryAfterSeconds() != null) {
      response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(exception.getRetryAfterSeconds()));
    }
    ProblemDetail problem = ProblemDetails.create(
        exception.getStatus(), exception.getCode(), exception.getMessage(), request);
    if (!exception.getErrors().isEmpty()) {
      problem.setProperty("errors", exception.getErrors());
    }
    return problem;
  }

  @ExceptionHandler(MethodArgumentNotValidException.class)
  public ProblemDetail handleValidation(
      MethodArgumentNotValidException exception, HttpServletRequest request) {
    List<FieldErrorDto> errors = exception.getBindingResult().getFieldErrors().stream()
        .map(GlobalExceptionHandler::toFieldError)
        .toList();
    ProblemDetail problem = ProblemDetails.create(
        HttpStatus.BAD_REQUEST, "validation_error", "Request validation failed.", request);
    problem.setProperty("errors", errors);
    return problem;
  }

  @ExceptionHandler(HttpMessageNotReadableException.class)
  public ProblemDetail handleUnreadableBody(
      HttpMessageNotReadableException exception, HttpServletRequest request) {
    log.debug(
        "Rejected unreadable request body on {}",
        RequestPaths.redact(request.getRequestURI()),
        exception);
    return ProblemDetails.create(
        HttpStatus.BAD_REQUEST,
        "invalid_json",
        "The request body is missing or is not valid JSON for this endpoint.",
        request);
  }

  @ExceptionHandler(MethodArgumentTypeMismatchException.class)
  public ProblemDetail handleTypeMismatch(
      MethodArgumentTypeMismatchException exception, HttpServletRequest request) {
    return ProblemDetails.create(
        HttpStatus.BAD_REQUEST,
        "invalid_parameter",
        "Parameter '" + exception.getName() + "' has an invalid value.",
        request);
  }

  @ExceptionHandler(MissingServletRequestParameterException.class)
  public ProblemDetail handleMissingParameter(
      MissingServletRequestParameterException exception, HttpServletRequest request) {
    return ProblemDetails.create(
        HttpStatus.BAD_REQUEST,
        "missing_parameter",
        "Required parameter '" + exception.getParameterName() + "' is missing.",
        request);
  }

  @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
  public ProblemDetail handleMethodNotSupported(
      HttpRequestMethodNotSupportedException exception, HttpServletRequest request) {
    return ProblemDetails.create(
        HttpStatus.METHOD_NOT_ALLOWED,
        "method_not_allowed",
        "HTTP method " + exception.getMethod() + " is not supported by this endpoint.",
        request);
  }

  @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
  public ProblemDetail handleMediaTypeNotSupported(
      HttpMediaTypeNotSupportedException exception, HttpServletRequest request) {
    return ProblemDetails.create(
        HttpStatus.UNSUPPORTED_MEDIA_TYPE,
        "unsupported_media_type",
        "The request content type is not supported by this endpoint.",
        request);
  }

  @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
  public ProblemDetail handleNotFound(Exception exception, HttpServletRequest request) {
    return ProblemDetails.create(
        HttpStatus.NOT_FOUND, "not_found", "The requested resource does not exist.", request);
  }

  @ExceptionHandler(DataIntegrityViolationException.class)
  public ProblemDetail handleIntegrityViolation(
      DataIntegrityViolationException exception, HttpServletRequest request) {
    log.warn(
        "Integrity violation on {}: {}",
        RequestPaths.redact(request.getRequestURI()),
        exception.getMostSpecificCause().getMessage());
    return ProblemDetails.create(
        HttpStatus.CONFLICT,
        "conflict",
        "The request conflicts with the current state of the resource.",
        request);
  }

  @ExceptionHandler(Exception.class)
  public ProblemDetail handleUnexpected(Exception exception, HttpServletRequest request) {
    // The exception type and message go into the first line as well as the stack trace, so the
    // root cause survives log pipelines that keep only the first line of a record.
    log.error(
        "Unhandled exception on {} {}: {}: {}",
        request.getMethod(),
        RequestPaths.redact(request.getRequestURI()),
        exception.getClass().getName(),
        exception.getMessage(),
        exception);
    return ProblemDetails.create(
        HttpStatus.INTERNAL_SERVER_ERROR,
        "internal_error",
        "An unexpected error occurred.",
        request);
  }

  private static FieldErrorDto toFieldError(FieldError error) {
    String message = error.getDefaultMessage() == null ? "is invalid" : error.getDefaultMessage();
    return new FieldErrorDto(error.getField(), message);
  }
}
