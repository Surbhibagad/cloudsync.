package com.cloudsync.security;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cloudsync.config.CorsProperties;
import java.util.List;
import org.junit.jupiter.api.Test;

class SecurityConfigTest {

    private final SecurityConfig config = new SecurityConfig();

    @Test
    void aWildcardCorsOriginIsRefused() {
        assertThatThrownBy(() -> config.corsConfigurationSource(new CorsProperties(List.of("*"))))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aBlankCorsOriginIsRefused() {
        assertThatThrownBy(() -> config.corsConfigurationSource(new CorsProperties(List.of("http://localhost:5500", " "))))
                .isInstanceOf(IllegalStateException.class);
    }
}
