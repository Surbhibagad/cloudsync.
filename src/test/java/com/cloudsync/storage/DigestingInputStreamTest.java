package com.cloudsync.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Random;
import org.junit.jupiter.api.Test;

class DigestingInputStreamTest {

    private static final String SHA256_OF_ABC = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    private static byte[] randomBytes(int length) {
        byte[] data = new byte[length];
        new Random(1).nextBytes(data);
        return data;
    }

    private static String sha256(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    @Test
    void hashesTheWellKnownTestVector() throws IOException {
        try (DigestingInputStream stream = new DigestingInputStream(
                new ByteArrayInputStream("abc".getBytes(StandardCharsets.US_ASCII)))) {
            stream.readAllBytes();

            assertThat(stream.sha256Hex()).isEqualTo(SHA256_OF_ABC);
            assertThat(stream.bytesRead()).isEqualTo(3);
        }
    }

    @Test
    void hashesAndCountsALargeStreamReadInOddSizedChunks() throws Exception {
        byte[] data = randomBytes(1_000_000);
        try (DigestingInputStream stream = new DigestingInputStream(new ByteArrayInputStream(data))) {
            byte[] chunk = new byte[7777];
            while (stream.read(chunk, 0, chunk.length) > 0) {
                // consume
            }

            assertThat(stream.sha256Hex()).isEqualTo(sha256(data));
            assertThat(stream.bytesRead()).isEqualTo(1_000_000);
        }
    }

    @Test
    void readingOneByteAtATimeGivesTheSameHash() throws IOException {
        try (DigestingInputStream stream = new DigestingInputStream(
                new ByteArrayInputStream("abc".getBytes(StandardCharsets.US_ASCII)))) {
            assertThat(stream.read()).isEqualTo('a');
            stream.read();
            stream.read();
            assertThat(stream.read()).isEqualTo(-1);

            assertThat(stream.sha256Hex()).isEqualTo(SHA256_OF_ABC);
        }
    }

    @Test
    void skippedBytesAreStillHashedSoTheDigestCannotBeCheated() throws Exception {
        byte[] data = randomBytes(10_000);
        try (DigestingInputStream stream = new DigestingInputStream(new ByteArrayInputStream(data))) {
            long skipped = stream.skip(10);
            stream.readAllBytes();

            assertThat(skipped).isEqualTo(10);
            assertThat(stream.sha256Hex()).isEqualTo(sha256(data));
        }
    }

    @Test
    void markAndResetAreNotSupportedBecauseTheyWouldHashBytesTwice() throws IOException {
        try (DigestingInputStream stream = new DigestingInputStream(new ByteArrayInputStream(new byte[1]))) {
            assertThat(stream.markSupported()).isFalse();
            assertThatThrownBy(stream::reset).isInstanceOf(IOException.class);
        }
    }
}
