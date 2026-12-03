package com.cloudsync.repository;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class FileSpecificationsTest {

    @Test
    void likeWildcardsTypedByTheUserAreEscapedSoTheyMatchLiterally() {
        assertThat(FileSpecifications.escapeLike("50%_off")).isEqualTo("50\\%\\_off");
    }

    @Test
    void theEscapeCharacterItselfIsEscapedFirst() {
        assertThat(FileSpecifications.escapeLike("a\\b%")).isEqualTo("a\\\\b\\%");
    }

    @Test
    void ordinaryTextIsUnchanged() {
        assertThat(FileSpecifications.escapeLike("report 2026")).isEqualTo("report 2026");
    }
}
