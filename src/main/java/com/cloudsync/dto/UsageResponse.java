package com.cloudsync.dto;

import java.util.List;

/**
 * The caller's storage usage.
 *
 * @param usedBytes      bytes in finished (ACTIVE) files
 * @param reservedBytes  bytes reserved by uploads that are still in progress
 * @param quotaBytes     the user's limit
 * @param availableBytes what can still be uploaded: quota minus used minus reserved, never below 0
 * @param fileCount      number of finished files
 * @param percentUsed    (used + reserved) as a percentage of the quota, one decimal
 * @param byContentType  usage per content type, biggest first
 */
public record UsageResponse(
        long usedBytes,
        long reservedBytes,
        long quotaBytes,
        long availableBytes,
        long fileCount,
        double percentUsed,
        List<UsageByType> byContentType) {
}
