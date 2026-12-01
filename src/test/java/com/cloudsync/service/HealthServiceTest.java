package com.cloudsync.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.cloudsync.dto.HealthResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class HealthServiceTest {

    private static final Instant FIXED_INSTANT = Instant.parse("2026-12-01T10:00:00Z");

    @Test
    void checkReturnsUpWithApplicationNameAndCurrentTime() {
        Clock fixedClock = Clock.fixed(FIXED_INSTANT, ZoneOffset.UTC);
        HealthService service = new HealthService(fixedClock);

        HealthResponse response = service.check();

        assertThat(response.status()).isEqualTo("UP");
        assertThat(response.application()).isEqualTo("cloudsync");
        assertThat(response.timestamp()).isEqualTo(FIXED_INSTANT);
    }
}
