package com.cloudsync.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Switches on {@code @Scheduled} methods (used by the stale-file cleanup job) and registers the
 * upload and reconciliation settings. Kept separate from the main class so web-layer tests, which load only the
 * controllers, never start a background job.
 */
@Configuration
@EnableScheduling
@EnableConfigurationProperties({UploadProperties.class, ReconcileProperties.class})
public class SchedulingConfig {
}
