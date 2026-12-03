package com.cloudsync.storage;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Wraps an input stream and computes the SHA-256 hash and the byte count of everything that passes
 * through it. The upload is therefore hashed WHILE it streams to object storage: the file is read
 * only once and never held in memory.
 *
 * <p>Read the result only after the stream has been consumed completely.
 */
public class DigestingInputStream extends FilterInputStream {

    private final MessageDigest digest;
    private long bytesRead;
    private String cachedHex;

    public DigestingInputStream(InputStream source) {
        super(source);
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            // Every Java platform is required to provide SHA-256, so this cannot happen.
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    @Override
    public int read() throws IOException {
        int value = in.read();
        if (value >= 0) {
            digest.update((byte) value);
            bytesRead++;
        }
        return value;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        int count = in.read(buffer, offset, length);
        if (count > 0) {
            digest.update(buffer, offset, count);
            bytesRead += count;
        }
        return count;
    }

    /** Skipped bytes would be missing from the hash, so skipping is done by reading and counting them. */
    @Override
    public long skip(long n) throws IOException {
        byte[] scratch = new byte[(int) Math.min(8192, Math.max(n, 0))];
        long skipped = 0;
        while (skipped < n) {
            int count = read(scratch, 0, (int) Math.min(scratch.length, n - skipped));
            if (count < 0) {
                break;
            }
            skipped += count;
        }
        return skipped;
    }

    /** Marking would let the same bytes be read twice and hashed twice, so it is not supported. */
    @Override
    public boolean markSupported() {
        return false;
    }

    @Override
    public synchronized void mark(int readLimit) {
        // not supported
    }

    @Override
    public synchronized void reset() throws IOException {
        throw new IOException("mark/reset is not supported");
    }

    public long bytesRead() {
        return bytesRead;
    }

    /** Lowercase hex SHA-256 of the bytes read so far. Call once, after the stream is fully read. */
    public String sha256Hex() {
        if (cachedHex == null) {
            cachedHex = HexFormat.of().formatHex(digest.digest());
        }
        return cachedHex;
    }
}
