package com.cloudsync.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cloudsync.exception.UnsupportedFileTypeException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class FileTypePolicyTest {

    private static void verify(String extension, byte[] bytes) {
        FileTypePolicy.verifyContent(extension, bytes, bytes.length);
    }

    // ---------- extension allowlist

    @Test
    void extensionsAreReadCaseInsensitively() {
        assertThat(FileTypePolicy.extensionOf("A.PNG")).isEqualTo("png");
        assertThat(FileTypePolicy.extensionOf("archive.tar.zip")).isEqualTo("zip");
        assertThat(FileTypePolicy.extensionOf("README")).isEmpty();
        assertThat(FileTypePolicy.extensionOf("trailing.")).isEmpty();
    }

    @Test
    void theServerAssignsTheContentTypeFromTheExtension() {
        assertThat(FileTypePolicy.contentTypeFor("x.PDF")).isEqualTo("application/pdf");
        assertThat(FileTypePolicy.contentTypeFor("x.jpeg")).isEqualTo("image/jpeg");
        assertThat(FileTypePolicy.contentTypeFor("x.jpg")).isEqualTo("image/jpeg");
    }

    @Test
    void executablesScriptsAndScriptCarryingFormatsAreRefused() {
        for (String name : new String[] {"x.exe", "x.bat", "x.sh", "x.js", "x.html", "x.svg", "x.php", "Makefile"}) {
            assertThatThrownBy(() -> FileTypePolicy.contentTypeFor(name))
                    .as(name)
                    .isInstanceOf(UnsupportedFileTypeException.class);
        }
    }

    // ---------- content check (magic numbers)

    @Test
    void realFilesOfEachKindAreAccepted() {
        assertThatCode(() -> {
            verify("png", new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0});
            verify("jpg", new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0});
            verify("gif", "GIF89a....".getBytes(StandardCharsets.US_ASCII));
            verify("pdf", "%PDF-1.7".getBytes(StandardCharsets.US_ASCII));
            verify("webp", "RIFF\0\0\0\0WEBPVP8 ".getBytes(StandardCharsets.ISO_8859_1));
            verify("docx", new byte[] {'P', 'K', 3, 4, 0});
            verify("txt", "hello".getBytes(StandardCharsets.UTF_8));
        }).doesNotThrowAnyException();
    }

    @Test
    void aTextFileRenamedToPngIsRefused() {
        assertThatThrownBy(() -> verify("png", "hello".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(UnsupportedFileTypeException.class);
    }

    @Test
    void aWindowsExecutableRenamedToPdfIsRefused() {
        assertThatThrownBy(() -> verify("pdf", new byte[] {'M', 'Z', 0, 0}))
                .isInstanceOf(UnsupportedFileTypeException.class);
    }

    @Test
    void binaryDataNamedAsTextIsRefused() {
        assertThatThrownBy(() -> verify("txt", new byte[] {'M', 'Z', 0, 0}))
                .isInstanceOf(UnsupportedFileTypeException.class);
    }

    @Test
    void aRiffFileThatIsNotWebpIsRefused() {
        assertThatThrownBy(() -> verify("webp", "RIFF\0\0\0\0WAVEfmt ".getBytes(StandardCharsets.ISO_8859_1)))
                .isInstanceOf(UnsupportedFileTypeException.class);
    }

    @Test
    void aHeaderThatIsTooShortIsRefused() {
        assertThatThrownBy(() -> verify("png", new byte[] {(byte) 0x89}))
                .isInstanceOf(UnsupportedFileTypeException.class);
    }

    @Test
    void bytesBeyondTheValidLengthAreIgnored() {
        byte[] buffer = new byte[10];                       // the rest of the buffer is zeros
        System.arraycopy("hello".getBytes(StandardCharsets.UTF_8), 0, buffer, 0, 5);

        assertThatCode(() -> FileTypePolicy.verifyContent("txt", buffer, 5)).doesNotThrowAnyException();
    }
}
