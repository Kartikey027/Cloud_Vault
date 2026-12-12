package com.cloudvault.storage;

import java.time.Instant;

/** One object of a bucket listing: what reconciliation needs to decide whether it is still used. */
public record StoredObjectInfo(String key, long size, Instant lastModified) {}
