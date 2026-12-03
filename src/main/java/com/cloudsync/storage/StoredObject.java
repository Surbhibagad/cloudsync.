package com.cloudsync.storage;

import java.time.Instant;

/** What the reconciliation job needs to know about one object in the bucket. */
public record StoredObject(String key, Instant lastModified) {
}
