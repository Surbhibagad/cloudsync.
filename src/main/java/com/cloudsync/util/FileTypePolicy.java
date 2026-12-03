package com.cloudsync.util;

import com.cloudsync.exception.UnsupportedFileTypeException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Decides which files CloudSync accepts. This is an ALLOWLIST: anything not listed is refused.
 *
 * <p>Two independent checks, because each alone is easy to fool:
 * <ol>
 *   <li><b>Extension</b> must be in the allowlist. The stored content type is derived from it by the
 *       server. The {@code Content-Type} the client sends is ignored, since a client can send anything.</li>
 *   <li><b>Content</b>: the first bytes of the file ("magic number") must match the extension. A text
 *       file renamed to {@code photo.png} or an executable renamed to {@code report.pdf} is refused.
 *       Plain-text formats must contain no NUL bytes.</li>
 * </ol>
 *
 * <p>Deliberately NOT allowed: HTML, SVG, JavaScript and executables. A browser can run script
 * embedded in those, so serving them back would be a cross-site-scripting risk.
 */
public final class FileTypePolicy {

    /** How many leading bytes are inspected. */
    public static final int HEADER_BYTES = 4096;

    private static final Map<String, String> CONTENT_TYPE_BY_EXTENSION = Map.ofEntries(
            Map.entry("txt", "text/plain"),
            Map.entry("md", "text/markdown"),
            Map.entry("csv", "text/csv"),
            Map.entry("json", "application/json"),
            Map.entry("pdf", "application/pdf"),
            Map.entry("png", "image/png"),
            Map.entry("jpg", "image/jpeg"),
            Map.entry("jpeg", "image/jpeg"),
            Map.entry("gif", "image/gif"),
            Map.entry("webp", "image/webp"),
            Map.entry("zip", "application/zip"),
            Map.entry("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
            Map.entry("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
            Map.entry("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"));

    private static final Set<String> TEXT_EXTENSIONS = Set.of("txt", "md", "csv", "json");

    private FileTypePolicy() {
    }

    /** The extensions that are accepted, sorted. Used in error messages and documentation. */
    public static Set<String> allowedExtensions() {
        return new TreeSet<>(CONTENT_TYPE_BY_EXTENSION.keySet());
    }

    /** Lowercase extension without the dot, or an empty string if there is none. */
    public static String extensionOf(String filename) {
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot == filename.length() - 1) {
            return "";
        }
        return filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /**
     * @return the content type the SERVER assigns to this file name
     * @throws UnsupportedFileTypeException if the extension is missing or not allowed
     */
    public static String contentTypeFor(String filename) {
        String contentType = CONTENT_TYPE_BY_EXTENSION.get(extensionOf(filename));
        if (contentType == null) {
            throw new UnsupportedFileTypeException(
                    "This file type is not allowed. Allowed extensions: " + String.join(", ", allowedExtensions()));
        }
        return contentType;
    }

    /**
     * Checks that the leading bytes of the file really look like the type its extension claims.
     *
     * @param extension lowercase extension, already known to be allowed
     * @param header    the first bytes of the file
     * @param length    how many bytes of {@code header} are valid
     */
    public static void verifyContent(String extension, byte[] header, int length) {
        boolean matches = switch (extension) {
            case "pdf" -> startsWith(header, length, ascii("%PDF-"));
            case "png" -> startsWith(header, length,
                    new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
            case "jpg", "jpeg" -> startsWith(header, length, new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF});
            case "gif" -> startsWith(header, length, ascii("GIF87a")) || startsWith(header, length, ascii("GIF89a"));
            case "webp" -> startsWith(header, length, ascii("RIFF"))
                    && length >= 12
                    && Arrays.equals(Arrays.copyOfRange(header, 8, 12), ascii("WEBP"));
            // .docx, .xlsx and .pptx are ZIP containers
            case "zip", "docx", "xlsx", "pptx" -> startsWith(header, length, new byte[] {'P', 'K', 3, 4});
            default -> TEXT_EXTENSIONS.contains(extension) && hasNoNulByte(header, length);
        };
        if (!matches) {
            throw new UnsupportedFileTypeException("The file content does not match its ." + extension + " extension");
        }
    }

    private static boolean startsWith(byte[] data, int length, byte[] prefix) {
        if (length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (data[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasNoNulByte(byte[] data, int length) {
        for (int i = 0; i < length; i++) {
            if (data[i] == 0) {
                return false;
            }
        }
        return true;
    }

    private static byte[] ascii(String text) {
        return text.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    }
}
