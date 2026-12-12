package com.cloudvault.upload.dto;

/** One stored part. {@code checksum} is present only for parts uploaded through the API. */
public record UploadPartDto(int partNumber, long size, String checksum, String eTag) {}
