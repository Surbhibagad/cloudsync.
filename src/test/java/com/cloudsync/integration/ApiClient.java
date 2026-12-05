package com.cloudsync.integration;

import com.jayway.jsonpath.JsonPath;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A tiny real-HTTP client for the integration tests: every call travels over a socket to the running
 * application, through the real security filters, exactly like a browser or curl would.
 */
final class ApiClient {

    /** A response with the helpers the tests need. */
    record Reply(int status, byte[] body, java.net.http.HttpHeaders headers) {
        String text() {
            return new String(body, StandardCharsets.UTF_8);
        }

        <T> T json(String path) {
            return JsonPath.read(text(), path);
        }

        String header(String name) {
            return headers.firstValue(name).orElse(null);
        }

        List<String> setCookies() {
            return headers.allValues("set-cookie");
        }

        /** The error code of the standard error body, or null. */
        String errorCode() {
            try {
                return JsonPath.read(text(), "$.error.code");
            } catch (RuntimeException e) {
                return null;
            }
        }
    }

    private final String base;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    ApiClient(int port) {
        this.base = "http://localhost:" + port;
    }

    Reply get(String path, String token) {
        return send(builder(path, token).GET());
    }

    Reply getWithCookie(String path, String jwt) {
        return send(builder(path, null).header("Cookie", "cloudsync_session=" + jwt).GET());
    }

    Reply delete(String path, String token) {
        return send(builder(path, token).DELETE());
    }

    Reply postJson(String path, String json, String token) {
        return send(builder(path, token).header("Content-Type", "application/json")
                .POST(BodyPublishers.ofString(json)));
    }

    Reply postJsonWithCookie(String path, String json, String jwt, boolean csrfHeader) {
        HttpRequest.Builder b = builder(path, null).header("Cookie", "cloudsync_session=" + jwt)
                .header("Content-Type", "application/json").POST(BodyPublishers.ofString(json));
        if (csrfHeader) {
            b.header("X-Requested-With", "CloudSync");
        }
        return send(b);
    }

    Reply deleteWithCookie(String path, String jwt, boolean csrfHeader) {
        HttpRequest.Builder b = builder(path, null).header("Cookie", "cloudsync_session=" + jwt).DELETE();
        if (csrfHeader) {
            b.header("X-Requested-With", "CloudSync");
        }
        return send(b);
    }

    Reply post(String path, String token) {
        return send(builder(path, token).POST(BodyPublishers.noBody()));
    }

    /** Multipart upload of one part named {@code file}. */
    Reply upload(String token, String filename, byte[] content) {
        return uploadPart(token, "file", filename, content);
    }

    Reply uploadPart(String token, String partName, String filename, byte[] content) {
        String boundary = "----cloudsync" + UUID.randomUUID();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(out, "--" + boundary + "\r\n");
        write(out, "Content-Disposition: form-data; name=\"" + partName + "\"; filename=\"" + filename + "\"\r\n");
        write(out, "Content-Type: application/octet-stream\r\n\r\n");
        out.writeBytes(content);
        write(out, "\r\n--" + boundary + "--\r\n");
        return send(builder("/api/v1/files", token)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(BodyPublishers.ofByteArray(out.toByteArray())));
    }

    /** Multipart request that has no file part at all. */
    Reply uploadWithoutFilePart(String token) {
        String boundary = "----cloudsync" + UUID.randomUUID();
        String body = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"note\"\r\n\r\nhello\r\n--" + boundary + "--\r\n";
        return send(builder("/api/v1/files", token)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(BodyPublishers.ofString(body)));
    }

    /** Raw-body upload to {@code /files/stream}; Content-Length is set by the JDK from the byte array. */
    Reply stream(String token, String filenameQuery, byte[] content, String contentType) {
        String query = filenameQuery == null ? "" : "?filename=" + filenameQuery;
        return send(builder("/api/v1/files/stream" + query, token)
                .header("Content-Type", contentType)
                .POST(BodyPublishers.ofByteArray(content)));
    }

    /** Same, but without a known length, so the JDK uses chunked transfer encoding. */
    Reply streamChunked(String token, String filenameQuery, byte[] content) {
        return send(builder("/api/v1/files/stream?filename=" + filenameQuery, token)
                .header("Content-Type", "application/octet-stream")
                .POST(BodyPublishers.ofInputStream(() -> new java.io.ByteArrayInputStream(content))));
    }

    /** A request with a raw Authorization header value, for malformed-token tests. */
    Reply getWithRawAuthorization(String path, String headerValue) {
        return send(builder(path, null).header("Authorization", headerValue).GET());
    }

    private HttpRequest.Builder builder(String path, String bearer) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(60));
        if (bearer != null) {
            b.header("Authorization", "Bearer " + bearer);
        }
        return b;
    }

    private Reply send(HttpRequest.Builder request) {
        try {
            HttpResponse<byte[]> response = http.send(request.build(), BodyHandlers.ofByteArray());
            return new Reply(response.statusCode(), response.body(), response.headers());
        } catch (IOException e) {
            throw new IllegalStateException("HTTP call failed: " + e, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void write(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
    }

    /** Collects the ids of all files from a list response. */
    static List<String> ids(Reply list) {
        List<String> ids = new ArrayList<>();
        List<Object> raw = list.json("$.content[*].id");
        raw.forEach(o -> ids.add(String.valueOf(o)));
        return ids;
    }
}
