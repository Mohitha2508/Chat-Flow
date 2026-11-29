package com.chatflow.service;

import org.springframework.core.io.Resource;

import java.io.IOException;
import java.io.InputStream;

/**
 * Pluggable binary storage. {@link LocalFileStorageService} writes to a configurable directory; an
 * S3/MinIO implementation can replace it without touching callers.
 */
public interface StorageService {

    record StoredFile(String storedName, long size, String sha256) { }

    /** Stores the stream under a new random name; fails if more than {@code maxBytes} are supplied. */
    StoredFile store(InputStream in, String extension, long maxBytes) throws IOException;

    Resource load(String storedName);

    void delete(String storedName);
}
