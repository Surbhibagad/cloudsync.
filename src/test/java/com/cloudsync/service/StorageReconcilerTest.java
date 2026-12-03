package com.cloudsync.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cloudsync.config.ReconcileProperties;
import com.cloudsync.dto.ReconciliationReport;
import com.cloudsync.entity.FileMetadata;
import com.cloudsync.entity.FileStatus;
import com.cloudsync.entity.User;
import com.cloudsync.exception.StorageException;
import com.cloudsync.repository.FileMetadataRepository;
import com.cloudsync.storage.StorageService;
import com.cloudsync.storage.StoredObject;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class StorageReconcilerTest {

    private static final Instant NOW = Instant.parse("2026-12-03T12:00:00Z");
    private static final Instant OLD = NOW.minus(Duration.ofDays(2));
    private static final Instant YOUNG = NOW.minus(Duration.ofMinutes(5));

    private final FileMetadataRepository files = mock(FileMetadataRepository.class);
    private final StorageService storage = mock(StorageService.class);
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final User owner = new User("Ada", "ada@example.com", "hash");

    private ReconcileProperties properties(boolean deleteOrphans, int maxDeletions) {
        return new ReconcileProperties(true, deleteOrphans, Duration.ofHours(1), Duration.ofHours(24), maxDeletions);
    }

    private StorageReconciler reconciler(boolean deleteOrphans, int maxDeletions) {
        return new StorageReconciler(files, storage, properties(deleteOrphans, maxDeletions), clock);
    }

    /** Makes the fake bucket contain these objects. */
    private void bucketContains(StoredObject... objects) {
        doAnswer(invocation -> {
            Consumer<StoredObject> consumer = invocation.getArgument(0);
            for (StoredObject object : objects) {
                consumer.accept(object);
            }
            return null;
        }).when(storage).forEachObject(any());
    }

    /** Makes the fake database have a record, in the given status, for each of these keys. */
    private void recordsExistFor(FileStatus status, String... keys) {
        List<FileMetadata> records = new ArrayList<>();
        for (String key : keys) {
            FileMetadata record = new FileMetadata(owner, "a.txt", key, "text/plain");
            if (status == FileStatus.ACTIVE) {
                record.markActive(1, "a".repeat(64));
            } else if (status == FileStatus.DELETING) {
                record.markDeleting();
            }
            records.add(record);
        }
        when(files.findByObjectKeyIn(anyCollection())).thenAnswer(invocation -> {
            Collection<String> asked = invocation.getArgument(0);
            return records.stream().filter(record -> asked.contains(record.getObjectKey())).toList();
        });
    }

    private static StoredObject object(String key, Instant modified) {
        return new StoredObject(key, modified);
    }

    @Test
    void objectsThatHaveARecordAreNeverTouched() {
        bucketContains(object("u/1", OLD), object("u/2", OLD));
        recordsExistFor(FileStatus.ACTIVE, "u/1", "u/2");
        when(files.countByStatus(FileStatus.ACTIVE)).thenReturn(2L);

        ReconciliationReport report = reconciler(true, 100).reconcile();

        assertThat(report.objectsScanned()).isEqualTo(2);
        assertThat(report.orphansFound()).isZero();
        assertThat(report.activeRecordsWithoutObject()).isZero();
        verify(storage, never()).delete(anyString());
    }

    @Test
    void anOldObjectWithoutARecordIsDeleted() {
        bucketContains(object("u/keep", OLD), object("u/orphan", OLD));
        recordsExistFor(FileStatus.ACTIVE, "u/keep");
        when(files.countByStatus(FileStatus.ACTIVE)).thenReturn(1L);

        ReconciliationReport report = reconciler(true, 100).reconcile();

        assertThat(report.orphansFound()).isEqualTo(1);
        assertThat(report.orphansDeleted()).isEqualTo(1);
        verify(storage).delete("u/orphan");
        verify(storage, never()).delete("u/keep");
    }

    @Test
    void aYoungObjectWithoutARecordIsLeftAloneBecauseItMayBelongToAnUploadInProgress() {
        bucketContains(object("u/young", YOUNG), object("u/keep", OLD));
        recordsExistFor(FileStatus.ACTIVE, "u/keep");
        when(files.countByStatus(FileStatus.ACTIVE)).thenReturn(1L);

        ReconciliationReport report = reconciler(true, 100).reconcile();

        assertThat(report.orphansWithinGrace()).isEqualTo(1);
        assertThat(report.orphansFound()).isZero();
        verify(storage, never()).delete(anyString());
    }

    @Test
    void anObjectWhoseRecordIsStillUploadingOrDeletingIsNotAnOrphan() {
        bucketContains(object("u/uploading", OLD), object("u/deleting", OLD));
        FileMetadata uploading = new FileMetadata(owner, "a.txt", "u/uploading", "text/plain");
        FileMetadata deleting = new FileMetadata(owner, "b.txt", "u/deleting", "text/plain");
        deleting.markDeleting();
        when(files.findByObjectKeyIn(anyCollection())).thenReturn(List.of(uploading, deleting));

        ReconciliationReport report = reconciler(true, 100).reconcile();

        assertThat(report.orphansFound()).isZero();
        verify(storage, never()).delete(anyString());
    }

    @Test
    void dryRunReportsOrphansButDeletesNothing() {
        bucketContains(object("u/keep", OLD), object("u/orphan", OLD));
        recordsExistFor(FileStatus.ACTIVE, "u/keep");
        when(files.countByStatus(FileStatus.ACTIVE)).thenReturn(1L);

        ReconciliationReport report = reconciler(false, 100).reconcile();

        assertThat(report.dryRun()).isTrue();
        assertThat(report.orphansFound()).isEqualTo(1);
        assertThat(report.orphansDeleted()).isZero();
        verify(storage, never()).delete(anyString());
    }

    @Test
    void deletionsPerRunAreCapped() {
        List<StoredObject> objects = new ArrayList<>();
        objects.add(object("u/keep-1", OLD));
        objects.add(object("u/keep-2", OLD));
        objects.add(object("u/keep-3", OLD));
        objects.add(object("u/keep-4", OLD));
        objects.add(object("u/keep-5", OLD));
        objects.add(object("u/keep-6", OLD));
        objects.add(object("u/keep-7", OLD));
        objects.add(object("u/keep-8", OLD));
        objects.add(object("u/keep-9", OLD));
        objects.add(object("u/keep-10", OLD));
        objects.add(object("u/orphan-1", OLD));
        objects.add(object("u/orphan-2", OLD));
        objects.add(object("u/orphan-3", OLD));
        bucketContains(objects.toArray(new StoredObject[0]));
        recordsExistFor(FileStatus.ACTIVE, "u/keep-1", "u/keep-2", "u/keep-3", "u/keep-4", "u/keep-5",
                "u/keep-6", "u/keep-7", "u/keep-8", "u/keep-9", "u/keep-10");
        when(files.countByStatus(FileStatus.ACTIVE)).thenReturn(10L);

        ReconciliationReport report = reconciler(true, 2).reconcile();

        assertThat(report.orphansFound()).isEqualTo(3);
        assertThat(report.orphansDeleted()).isEqualTo(2);   // the third waits for the next run
    }

    @Test
    void theCircuitBreakerRefusesToDeleteWhenMostObjectsLookOrphanedBecauseThatMeansTheWrongDatabase() {
        List<StoredObject> objects = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            objects.add(object("u/" + i, OLD));
        }
        bucketContains(objects.toArray(new StoredObject[0]));
        recordsExistFor(FileStatus.ACTIVE, "u/0");   // only 1 of 20 has a record
        when(files.countByStatus(FileStatus.ACTIVE)).thenReturn(1L);

        ReconciliationReport report = reconciler(true, 100).reconcile();

        assertThat(report.deletionBlocked()).isTrue();
        assertThat(report.orphansFound()).isEqualTo(19);
        assertThat(report.orphansDeleted()).isZero();
        verify(storage, never()).delete(anyString());
    }

    @Test
    void aRecordThatAppearsBeforeTheDeletionSavesTheObject() {
        bucketContains(object("u/keep", OLD), object("u/late", OLD));
        recordsExistFor(FileStatus.ACTIVE, "u/keep");
        when(files.countByStatus(FileStatus.ACTIVE)).thenReturn(1L);
        when(files.existsByObjectKey("u/late")).thenReturn(true);   // created after the scan

        ReconciliationReport report = reconciler(true, 100).reconcile();

        assertThat(report.orphansDeleted()).isZero();
        verify(storage, never()).delete("u/late");
    }

    @Test
    void oneFailingDeletionDoesNotStopTheOthers() {
        bucketContains(object("u/keep", OLD), object("u/bad", OLD), object("u/good", OLD));
        recordsExistFor(FileStatus.ACTIVE, "u/keep");
        when(files.countByStatus(FileStatus.ACTIVE)).thenReturn(1L);
        doThrow(new StorageException("down", null)).when(storage).delete("u/bad");

        ReconciliationReport report = reconciler(true, 100).reconcile();

        assertThat(report.orphansFound()).isEqualTo(2);
        assertThat(report.orphansDeleted()).isEqualTo(1);
        verify(storage).delete("u/good");
    }

    @Test
    void activeRecordsWithoutAnObjectAreReportedButNeverDeleted() {
        bucketContains(object("u/present", OLD));
        recordsExistFor(FileStatus.ACTIVE, "u/present");
        when(files.countByStatus(FileStatus.ACTIVE)).thenReturn(3L);   // two records have no object

        ReconciliationReport report = reconciler(true, 100).reconcile();

        assertThat(report.activeRecordsWithoutObject()).isEqualTo(2);
        verify(files, never()).delete(any(FileMetadata.class));
    }

    @Test
    void theScheduledEntryPointDoesNothingWhenDisabledAndNeverThrows() {
        StorageReconciler disabled = new StorageReconciler(files, storage,
                new ReconcileProperties(false, true, Duration.ofHours(1), Duration.ofHours(24), 100), clock);
        disabled.scheduledRun();
        verify(storage, never()).forEachObject(any());

        doThrow(new StorageException("down", null)).when(storage).forEachObject(any());
        reconciler(true, 100).scheduledRun();   // would fail the test if it threw
    }
}
