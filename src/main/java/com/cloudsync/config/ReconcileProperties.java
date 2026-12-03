package com.cloudsync.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Settings of the storage reconciliation job ({@code cloudsync.reconcile.*}).
 *
 * @param enabled            run on a schedule (the admin endpoint always works)
 * @param deleteOrphans      false = report only ("dry run"), nothing is ever deleted
 * @param orphanGrace        an object newer than this is never treated as an orphan
 * @param interval           time between scheduled runs (ISO-8601, for example PT24H)
 * @param maxDeletionsPerRun upper limit of deletions in one run, so a bug cannot wipe the bucket
 */
@Validated
@ConfigurationProperties(prefix = "cloudsync.reconcile")
public record ReconcileProperties(
        boolean enabled,
        boolean deleteOrphans,
        @NotNull Duration orphanGrace,
        @NotNull Duration interval,
        @Min(1) int maxDeletionsPerRun) {
}
