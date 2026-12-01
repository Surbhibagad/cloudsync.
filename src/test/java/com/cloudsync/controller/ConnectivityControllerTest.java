package com.cloudsync.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.cloudsync.dto.ConnectivityResponse;
import com.cloudsync.service.ConnectivityService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class ConnectivityControllerTest {

    private final ConnectivityService service = mock(ConnectivityService.class);
    private final ConnectivityController controller = new ConnectivityController(service);

    @Test
    void returns200WhenEverythingIsUp() {
        when(service.check()).thenReturn(new ConnectivityResponse("UP", "UP", "UP"));

        ResponseEntity<ConnectivityResponse> response = controller.dependencies();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().status()).isEqualTo("UP");
    }

    @Test
    void returns503WhenADependencyIsDown() {
        when(service.check()).thenReturn(new ConnectivityResponse("DOWN", "UP", "DOWN"));

        ResponseEntity<ConnectivityResponse> response = controller.dependencies();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody().storage()).isEqualTo("DOWN");
    }
}
