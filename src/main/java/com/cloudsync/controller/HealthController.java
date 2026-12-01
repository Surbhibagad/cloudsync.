package com.cloudsync.controller;

import com.cloudsync.dto.HealthResponse;
import com.cloudsync.service.HealthService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Simple liveness endpoint: {@code GET /api/v1/health}.
 *
 * <p>The controller only maps HTTP to a service call. It contains no business logic.
 */
@RestController
@RequestMapping("/api/v1/health")
public class HealthController {

    private final HealthService healthService;

    public HealthController(HealthService healthService) {
        this.healthService = healthService;
    }

    @GetMapping
    public HealthResponse health() {
        return healthService.check();
    }
}
