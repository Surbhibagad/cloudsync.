package com.cloudsync;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Entry point of the CloudSync backend.
 *
 * <p>{@link SpringBootApplication} combines three things: configuration, component scanning
 * of {@code com.cloudsync} and all its sub-packages, and auto-configuration based on the
 * libraries on the classpath.
 */
@SpringBootApplication
public class CloudSyncApplication {

    public static void main(String[] args) {
        SpringApplication.run(CloudSyncApplication.class, args);
    }
}
