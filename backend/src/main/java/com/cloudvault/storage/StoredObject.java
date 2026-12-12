package com.cloudvault.storage;

/** Metadata of an object as reported by the object store. */
public record StoredObject(String key, long size, String contentType, String eTag) {}
