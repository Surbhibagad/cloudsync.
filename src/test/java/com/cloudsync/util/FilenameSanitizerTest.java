package com.cloudsync.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cloudsync.exception.InvalidRequestException;
import org.junit.jupiter.api.Test;

class FilenameSanitizerTest {

    @Test
    void aNormalNameIsKeptAsItIs() {
        assertThat(FilenameSanitizer.sanitize("report.pdf")).isEqualTo("report.pdf");
    }

    @Test
    void directoryPartsAreRemovedSoPathTraversalIsImpossible() {
        assertThat(FilenameSanitizer.sanitize("../../etc/passwd.txt")).isEqualTo("passwd.txt");
        assertThat(FilenameSanitizer.sanitize("..\\..\\Windows\\a.txt")).isEqualTo("a.txt");
        assertThat(FilenameSanitizer.sanitize("C:\\Users\\me\\a.txt")).isEqualTo("a.txt");
        assertThat(FilenameSanitizer.sanitize("/absolute/path/b.txt")).isEqualTo("b.txt");
    }

    @Test
    void controlCharactersIncludingNulAreRemoved() {
        assertThat(FilenameSanitizer.sanitize("a\u0000b\n.txt")).isEqualTo("ab.txt");
    }

    @Test
    void invisibleDirectionOverridesUsedForFilenameSpoofingAreRemoved() {
        assertThat(FilenameSanitizer.sanitize("evil\u202Efdp.exe")).isEqualTo("evilfdp.exe");
    }

    @Test
    void charactersThatWindowsForbidsAreReplaced() {
        assertThat(FilenameSanitizer.sanitize("a<b>c.txt")).isEqualTo("a_b_c.txt");
    }

    @Test
    void leadingDotsAndSurroundingWhitespaceAreStripped() {
        assertThat(FilenameSanitizer.sanitize("..htaccess")).isEqualTo("htaccess");
        assertThat(FilenameSanitizer.sanitize("  a.txt. . ")).isEqualTo("a.txt");
    }

    @Test
    void unicodeIsNormalizedToOneForm() {
        // "e" followed by a combining accent becomes the single precomposed character.
        assertThat(FilenameSanitizer.sanitize("re\u0301sume\u0301.pdf")).isEqualTo("r\u00e9sum\u00e9.pdf");
    }

    @Test
    void namesWithNothingUsableLeftAreRejected() {
        assertThatThrownBy(() -> FilenameSanitizer.sanitize("..")).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> FilenameSanitizer.sanitize("dir/")).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> FilenameSanitizer.sanitize("   ")).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> FilenameSanitizer.sanitize(null)).isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void theLengthLimitMatchesTheDatabaseColumn() {
        assertThat(FilenameSanitizer.sanitize("a".repeat(251) + ".txt")).hasSize(255);
        assertThatThrownBy(() -> FilenameSanitizer.sanitize("a".repeat(252) + ".txt"))
                .isInstanceOf(InvalidRequestException.class);
    }
}
