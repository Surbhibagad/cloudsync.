package com.cloudsync.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.cloudsync.dto.HealthResponse;
import com.cloudsync.service.HealthService;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class HealthControllerTest {

    @Test
    void healthDelegatesToServiceAndReturnsItsResponse() {
        HealthService service = mock(HealthService.class);
        HealthResponse expected = new HealthResponse("UP", "cloudsync", Instant.parse("2026-12-01T10:00:00Z"));
        when(service.check()).thenReturn(expected);

        HealthController controller = new HealthController(service);

        assertThat(controller.health()).isSameAs(expected);
    }
}
