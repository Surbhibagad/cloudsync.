package com.cloudsync.controller;

import com.cloudsync.dto.ConnectivityResponse;
import com.cloudsync.service.ConnectivityService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/v1/health/dependencies}: reports whether PostgreSQL and object storage are
 * reachable. Returns 200 if both are UP and 503 otherwise.
 */
@RestController
@RequestMapping("/api/v1/health/dependencies")
@Tag(name = "Health", description = "Is the service running, and are its dependencies reachable")
public class ConnectivityController {

    private final ConnectivityService connectivityService;

    public ConnectivityController(ConnectivityService connectivityService) {
        this.connectivityService = connectivityService;
    }

    @Operation(summary = "Database and object storage connectivity",
            description = "200 when both are UP, 503 when either is DOWN. Never shows hostnames or credentials.")
    @GetMapping
    public ResponseEntity<ConnectivityResponse> dependencies() {
        ConnectivityResponse response = connectivityService.check();
        HttpStatus status = "UP".equals(response.status()) ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE;
        return ResponseEntity.status(status).body(response);
    }
}
