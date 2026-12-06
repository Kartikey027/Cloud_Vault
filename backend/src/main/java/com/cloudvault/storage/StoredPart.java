package com.cloudvault.storage;

/** One part of a multipart upload. The eTag is what the store needs to assemble the object. */
public record StoredPart(int partNumber, long size, String eTag) {}
