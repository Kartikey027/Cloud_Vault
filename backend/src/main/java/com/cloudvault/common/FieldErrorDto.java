package com.cloudvault.common;

/** A single field-level validation failure, surfaced in the {@code errors} array of a problem. */
public record FieldErrorDto(String field, String message) {}
