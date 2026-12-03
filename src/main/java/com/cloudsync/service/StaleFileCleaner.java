package com.cloudsync.service;

import com.cloudsync.config.UploadProperties;
import com.cloudsync.entity.FileMetadata;
import com.cloudsync.entity.FileStatus;
import com.cloudsync.repository.FileMetadataRepository;
import com.cloudsync.storage.StorageService;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Background job that repairs what a crash or a storage outage left half-finished.
 *
 * <ul>
 *   <li>An UPLOADING row older than {@code staleUploadAfter}: the upload died. Remove the object
 *       (it may or may not exist) and the row.</li>
 *   <li>A DELETING row older than {@code staleDeleteAfter}: a delete was requested but did not
 *       finish. Finish it.</li>
 * </ul>
 *
 * Both repairs are idempotent (removing a missing object is not an error), so running the job twice,
 * or on two application instances at once, is harmless. One failing row never stops the others.
 */
@Component
public class StaleFileCleaner {

    private static final Logger log = LoggerFactory.getLogger(StaleFileCleaner.class);

    private final FileMetadataRepository files;
    private final StorageService storage;
    private final UploadProperties properties;
    private final Clock clock;

    public StaleFileCleaner(FileMetadataRepository files, StorageService storage,
                            UploadProperties properties, Clock clock) {
        this.files = files;
        this.storage = storage;
        this.properties = properties;
        this.clock = clock;
    }

    /** Entry point called by Spring on a schedule. Must never throw, or the schedule would stop logging. */
    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "${cloudsync.upload.cleanup-interval}")
    public void scheduledRun() {
        try {
            int cleaned = runOnce();
            if (cleaned > 0) {
                log.info("Cleanup finished {} stale file record(s)", cleaned);
            }
        } catch (RuntimeException e) {
            log.error("Cleanup run failed", e);
        }
    }

    /** One pass. Returns how many rows were fully repaired. Public so tests can call it directly. */
    public int runOnce() {
        Instant now = Instant.now(clock);
        return purge(FileStatus.UPLOADING, now.minus(properties.staleUploadAfter()))
                + purge(FileStatus.DELETING, now.minus(properties.staleDeleteAfter()));
    }

    private int purge(FileStatus status, Instant cutoff) {
        List<FileMetadata> stale = files.findTop100ByStatusAndUpdatedAtBeforeOrderByUpdatedAtAsc(status, cutoff);
        int repaired = 0;
        for (FileMetadata file : stale) {
            try {
                storage.delete(file.getObjectKey());   // object first, then the row
                files.delete(file);
                repaired++;
            } catch (RuntimeException e) {
                log.warn("Could not clean up {} file {}; will retry on the next run", status, file.getId(), e);
            }
        }
        return repaired;
    }
}
