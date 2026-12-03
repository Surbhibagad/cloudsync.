package com.cloudsync.service;

import java.io.InputStream;

/**
 * A file ready to be sent to the client. The {@code content} stream is open and MUST be closed by
 * whoever receives this object.
 */
public record FileDownload(String filename, String contentType, long sizeBytes, InputStream content) {
}
