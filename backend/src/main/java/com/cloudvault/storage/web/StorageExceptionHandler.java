package com.cloudvault.storage.web;

import com.cloudvault.common.ProblemDetails;
import com.cloudvault.metrics.CloudVaultMetrics;
import com.cloudvault.storage.ObjectNotFoundException;
import com.cloudvault.storage.StorageException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Turns storage failures into problem documents without leaking endpoint, bucket or key details. */
@RestControllerAdvice
public class StorageExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(StorageExceptionHandler.class);

  private final CloudVaultMetrics metrics;

  public StorageExceptionHandler(CloudVaultMetrics metrics) {
    this.metrics = metrics;
  }

  @ExceptionHandler(ObjectNotFoundException.class)
  public ProblemDetail handleNotFound(
      ObjectNotFoundException exception, HttpServletRequest request) {
    log.warn("Object not found on {} {}", request.getMethod(), request.getRequestURI());
    return ProblemDetails.create(
        HttpStatus.NOT_FOUND, "not_found", "The requested object does not exist.", request);
  }

  @ExceptionHandler(StorageException.class)
  public ProblemDetail handleUnavailable(StorageException exception, HttpServletRequest request) {
    metrics.storageError();
    log.error(
        "Object storage failure on {} {}: {}",
        request.getMethod(),
        request.getRequestURI(),
        exception.getMessage());
    return ProblemDetails.create(
        HttpStatus.SERVICE_UNAVAILABLE,
        "storage_error",
        "Object storage is temporarily unavailable.",
        request);
  }
}
