package com.cloudsync.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Bad uploads are refused with a clear error, and a refusal leaves no row, no object and no used quota behind. */
class InvalidUploadIT extends IntegrationTestBase {

    private void assertNothingWasKept(TestUser user) {
        assertThat(fileRows(user)).as("file records").isZero();
        assertThat(objectKeys(user)).as("stored objects").isEmpty();
        ApiClient.Reply usage = api.get("/api/v1/usage", user.token());
        assertThat(usage.<Integer>json("$.usedBytes")).isZero();
        assertThat(usage.<Integer>json("$.reservedBytes")).isZero();
    }

    @Test
    void aDisallowedExtensionIsRefused() {
        TestUser user = newUser();

        ApiClient.Reply exe = api.upload(user.token(), "malware.exe", text("MZ not really"));
        ApiClient.Reply html = api.upload(user.token(), "page.html", text("<script>alert(1)</script>"));
        ApiClient.Reply noExtension = api.upload(user.token(), "README", text("hello"));

        assertThat(exe.status()).isEqualTo(415);
        assertThat(exe.errorCode()).isEqualTo("UNSUPPORTED_FILE_TYPE");
        assertThat(html.status()).isEqualTo(415);
        assertThat(noExtension.status()).isEqualTo(415);
        assertNothingWasKept(user);
    }

    @Test
    void contentThatDoesNotMatchTheExtensionIsRefused() {
        TestUser user = newUser();

        ApiClient.Reply fakePng = api.upload(user.token(), "photo.png", text("this is plain text, not a PNG"));
        ApiClient.Reply fakePdf = api.upload(user.token(), "paper.pdf", text("this is plain text, not a PDF"));
        ApiClient.Reply binaryAsText = api.upload(user.token(), "notes.txt", new byte[] {'a', 0, 'b', 0, 1, 2, 3});

        assertThat(fakePng.status()).isEqualTo(415);
        assertThat(fakePdf.status()).isEqualTo(415);
        assertThat(binaryAsText.status()).isEqualTo(415);
        assertNothingWasKept(user);
    }

    @Test
    void anEmptyFileIsRefused() {
        TestUser user = newUser();

        ApiClient.Reply reply = api.upload(user.token(), "empty.txt", new byte[0]);

        assertThat(reply.status()).isEqualTo(400);
        assertThat(reply.errorCode()).isEqualTo("INVALID_REQUEST");
        assertNothingWasKept(user);
    }

    @Test
    void aRequestWithoutTheFilePartIsRefused() {
        TestUser user = newUser();

        assertThat(api.uploadWithoutFilePart(user.token()).status()).isEqualTo(400);
        assertThat(api.uploadPart(user.token(), "wrong-part-name", "a.txt", text("x")).status()).isEqualTo(400);
        assertNothingWasKept(user);
    }

    @Test
    void aPathTraversalFilenameIsReducedToItsLastSegment() {
        TestUser user = newUser();

        ApiClient.Reply reply = api.upload(user.token(), "../../etc/passwd.txt", text("not a real passwd " + UUID.randomUUID()));

        assertThat(reply.status()).isEqualTo(201);
        assertThat(reply.<String>json("$.originalFilename")).isEqualTo("passwd.txt");
        // The storage key never contains anything the client sent.
        assertThat(objectKeyOf(reply.json("$.id"))).matches(user.id() + "/[0-9a-f-]{36}");
    }

    @Test
    void streamUploadsAreValidatedLikeFormUploads() {
        TestUser user = newUser();

        assertThat(api.stream(user.token(), null, text("x"), "application/octet-stream").status())
                .as("missing filename").isEqualTo(400);
        assertThat(api.stream(user.token(), "a.txt", new byte[0], "application/octet-stream").status())
                .as("zero length").isEqualTo(400);
        assertThat(api.streamChunked(user.token(), "a.txt", text("chunked body")).status())
                .as("no Content-Length").isEqualTo(400);
        assertThat(api.stream(user.token(), "a.txt", text("{}"), "application/json").status())
                .as("wrong content type").isEqualTo(415);
        assertThat(api.stream(user.token(), "a.exe", text("MZ"), "application/octet-stream").status())
                .as("disallowed extension").isEqualTo(415);
        assertThat(api.stream(user.token(), "a.png", text("not a png"), "application/octet-stream").status())
                .as("content mismatch").isEqualTo(415);
        assertNothingWasKept(user);
    }
}
