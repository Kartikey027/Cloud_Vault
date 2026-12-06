package com.cloudvault.upload.dto;

import java.util.List;

/**
 * Optional. When {@code parts} is given it must list every part the client believes is stored, with
 * the eTag the store reported; completion rejects the request if the store disagrees. When it is
 * omitted the server uses the store's own part list.
 */
public record CompleteUploadRequest(List<Part> parts) {

  public record Part(int partNumber, String eTag) {}
}
