package com.cloudsync.dto;

/**
 * Result of one reconciliation run (see StorageReconciler).
 *
 * @param objectsScanned          objects found in the bucket
 * @param orphansWithinGrace      objects without a record that are too new to be touched
 * @param orphansFound            objects without a record that are past the grace period
 * @param orphansDeleted          how many of those were deleted
 * @param deletionBlocked         true if deletion was refused by a safety limit
 * @param dryRun                  true if the job is configured to report only
 * @param activeRecordsWithoutObject approximate number of ACTIVE records whose object seems to be missing (data-loss indicator)
 */
public record ReconciliationReport(
        int objectsScanned,
        int orphansWithinGrace,
        int orphansFound,
        int orphansDeleted,
        boolean deletionBlocked,
        boolean dryRun,
        long activeRecordsWithoutObject) {
}
