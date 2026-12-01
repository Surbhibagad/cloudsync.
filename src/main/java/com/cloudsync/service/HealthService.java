package com.cloudsync.service;

import com.cloudsync.dto.HealthResponse;
import java.time.Clock;
import org.springframework.stereotype.Service;

/**
 * Builds the health response. It lives in the service layer so controllers stay free of logic.
 *
 * <p>The {@link Clock} is injected through the constructor (constructor injection), which makes
 * the dependency explicit and the class easy to test.
 */
@Service
public class HealthService {

    private static final String STATUS_UP = "UP";
    private static final String APPLICATION_NAME = "cloudsync";

    private final Clock clock;

    public HealthService(Clock clock) {
        this.clock = clock;
    }

    public HealthResponse check() {
        return new HealthResponse(STATUS_UP, APPLICATION_NAME, clock.instant());
    }
}
