package com.cloudsync.service;

import com.cloudsync.config.ReconcileProperties;
import com.cloudsync.dto.ReconciliationReport;
import com.cloudsync.entity.FileMetadata;
import com.cloudsync.entity.FileStatus;
import com.cloudsync.repository.FileMetadataRepository;
import com.cloudsync.storage.StorageService;
import com.cloudsync.storage.StoredObject;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Finds and removes ORPHANED objects: objects in the bucket that have no database record.
 *
 * <p><b>How orphans can happen.</b> The normal protocol never creates one (the record is written
 * before the object and deleted after it, see FileService). Remaining causes are rare but real: the
 * database was restored from an older backup, someone deleted rows by hand, a bug, or an object that
 * was written by a request whose cleanup failed while the database was also down.
 *
 * <p><b>The strategy, and why each safeguard exists.</b>
 * <ol>
 *   <li><b>Grace period</b> (default 1 hour): an object younger than that is never touched. This
 *       protects objects of uploads in progress and absorbs clock differences.</li>
 *   <li><b>Re-check before deleting</b>: right before each deletion the record lookup is repeated.</li>
 *   <li><b>Cap per run</b> (default 100): a bug or a misconfiguration can only do limited damage.</li>
 *   <li><b>Circuit breaker</b>: if more than half of all objects look orphaned, that almost certainly
 *       means the job is looking at the wrong database or the database was lost, so nothing is deleted
 *       and an error is logged. Deleting would turn a recoverable situation into data loss.</li>
 *   <li><b>Dry-run mode</b> ({@code RECONCILE_DELETE_ORPHANS=false}): report only.</li>
 * </ol>
 *
 * <p>The opposite problem, an ACTIVE record whose object is gone (data loss), is never auto-repaired,
 * because the user's data is already lost and the record is the only evidence. It is only counted
 * (approximately) and logged as an error so an operator can investigate.
 *
 * <p>Listing a bucket is O(number of objects). Keys are checked against the database in batches of
 * 500, so memory use stays small, but a huge bucket makes a run slow. That is why it runs daily and
 * not continuously.
 */
@Component
public class StorageReconciler {

    private static final Logger log = LoggerFactory.getLogger(StorageReconciler.class);

    private static final int BATCH_SIZE = 500;
    /** The circuit breaker only applies once there are enough objects for the ratio to mean something. */
    private static final int MIN_OBJECTS_FOR_BREAKER = 10;

    private final FileMetadataRepository files;
    private final StorageService storage;
    private final ReconcileProperties properties;
    private final Clock clock;

    public StorageReconciler(FileMetadataRepository files, StorageService storage,
                             ReconcileProperties properties, Clock clock) {
        this.files = files;
        this.storage = storage;
        this.properties = properties;
        this.clock = clock;
    }

    /** Called by Spring on a schedule. Never throws. */
    @Scheduled(initialDelayString = "PT5M", fixedDelayString = "${cloudsync.reconcile.interval}")
    public void scheduledRun() {
        if (!properties.enabled()) {
            return;
        }
        try {
            ReconciliationReport report = reconcile();
            log.info("Reconciliation finished: {}", report);
        } catch (RuntimeException e) {
            log.error("Reconciliation run failed", e);
        }
    }

    /** One full pass. Also available to administrators through POST /api/v1/admin/reconcile. */
    public ReconciliationReport reconcile() {
        Instant graceCutoff = Instant.now(clock).minus(properties.orphanGrace());

        Scan scan = new Scan();
        List<StoredObject> batch = new ArrayList<>(BATCH_SIZE);
        storage.forEachObject(object -> {
            scan.scanned++;
            batch.add(object);
            if (batch.size() >= BATCH_SIZE) {
                classify(batch, graceCutoff, scan);
                batch.clear();
            }
        });
        classify(batch, graceCutoff, scan);

        int deleted = 0;
        boolean blocked = false;
        boolean dryRun = !properties.deleteOrphans();

        if (!scan.orphans.isEmpty() && dryRun) {
            log.warn("Reconciliation found {} orphaned object(s); dry-run mode, nothing deleted", scan.orphans.size());
        } else if (!scan.orphans.isEmpty()) {
            if (scan.scanned >= MIN_OBJECTS_FOR_BREAKER && scan.orphans.size() * 2 > scan.scanned) {
                blocked = true;
                log.error("Reconciliation refuses to delete: {} of {} objects look orphaned. This usually means the "
                        + "wrong database or a lost database, not real orphans. Investigate before deleting anything.",
                        scan.orphans.size(), scan.scanned);
            } else {
                deleted = deleteOrphans(scan.orphans);
            }
        }

        long activeRows = files.countByStatus(FileStatus.ACTIVE);
        long missing = Math.max(0, activeRows - scan.matchedActive);
        if (missing > 0) {
            log.error("About {} active file record(s) have no object in storage. Their content may be lost.", missing);
        }

        return new ReconciliationReport(scan.scanned, scan.withinGrace, scan.orphans.size(), deleted, blocked, dryRun, missing);
    }

    /** Looks up one batch of keys with a single query and sorts each object into matched, too young, or orphan. */
    private void classify(List<StoredObject> batch, Instant graceCutoff, Scan scan) {
        if (batch.isEmpty()) {
            return;
        }
        Set<String> keys = batch.stream().map(StoredObject::key).collect(Collectors.toSet());
        Map<String, FileMetadata> records = files.findByObjectKeyIn(keys).stream()
                .collect(Collectors.toMap(FileMetadata::getObjectKey, Function.identity(), (a, b) -> a));

        for (StoredObject object : batch) {
            FileMetadata record = records.get(object.key());
            if (record != null) {
                if (record.getStatus() == FileStatus.ACTIVE) {
                    scan.matchedActive++;
                }
            } else if (object.lastModified().isAfter(graceCutoff)) {
                scan.withinGrace++;
            } else {
                scan.orphans.add(object.key());
            }
        }
    }

    private int deleteOrphans(List<String> orphanKeys) {
        int deleted = 0;
        Set<String> seen = new HashSet<>();
        for (String key : orphanKeys) {
            if (deleted >= properties.maxDeletionsPerRun()) {
                log.warn("Reconciliation reached the limit of {} deletions per run; the rest is left for the next run",
                        properties.maxDeletionsPerRun());
                break;
            }
            if (!seen.add(key)) {
                continue;
            }
            try {
                if (files.existsByObjectKey(key)) {
                    continue;   // a record appeared in the meantime: not an orphan after all
                }
                storage.delete(key);
                deleted++;
            } catch (RuntimeException e) {
                log.warn("Could not delete orphaned object {}; will retry on the next run", key, e);
            }
        }
        return deleted;
    }

    /** Counters of one run. Plain fields are fine: a run is single-threaded. */
    private static final class Scan {
        int scanned;
        int withinGrace;
        long matchedActive;
        final List<String> orphans = new ArrayList<>();
    }
}
