package com.cloudsync.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Provides the application-wide {@link Clock}.
 *
 * <p>Classes that need the current time receive this clock through their constructor instead
 * of calling {@code Instant.now()} directly. Tests can then inject a fixed clock and get
 * predictable results.
 */
@Configuration
public class ClockConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
