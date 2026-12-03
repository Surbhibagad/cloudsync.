package com.cloudsync.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cloudsync.config.UploadProperties;
import com.cloudsync.entity.FileMetadata;
import com.cloudsync.entity.FileStatus;
import com.cloudsync.entity.User;
import com.cloudsync.exception.StorageException;
import com.cloudsync.repository.FileMetadataRepository;
import com.cloudsync.storage.StorageService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.util.unit.DataSize;

class StaleFileCleanerTest {

    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");

    private final FileMetadataRepository files = mock(FileMetadataRepository.class);
    private final StorageService storage = mock(StorageService.class);
    private final UploadProperties properties = new UploadProperties(
            DataSize.ofMegabytes(100), DataSize.ofGigabytes(1), Duration.ofHours(1), Duration.ofMinutes(2), Duration.ofMinutes(10));
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    private final StaleFileCleaner cleaner = new StaleFileCleaner(files, storage, properties, clock);

    private final User owner = new User("Ada", "ada@example.com", "hash");

    private FileMetadata row(String key) {
        return new FileMetadata(owner, "a.txt", key, "text/plain");
    }

    @Test
    void usesTheConfiguredAgeLimitsForEachStatus() {
        cleaner.runOnce();

        verify(files).findTop100ByStatusAndUpdatedAtBeforeOrderByUpdatedAtAsc(FileStatus.UPLOADING, NOW.minus(Duration.ofHours(1)));
        verify(files).findTop100ByStatusAndUpdatedAtBeforeOrderByUpdatedAtAsc(FileStatus.DELETING, NOW.minus(Duration.ofMinutes(2)));
    }

    @Test
    void staleUploadsAndStaleDeletesAreFinishedObjectFirstThenRow() {
        FileMetadata abandonedUpload = row("u/upload-1");
        FileMetadata unfinishedDelete = row("u/delete-1");
        when(files.findTop100ByStatusAndUpdatedAtBeforeOrderByUpdatedAtAsc(eq(FileStatus.UPLOADING), any(Instant.class)))
                .thenReturn(List.of(abandonedUpload));
        when(files.findTop100ByStatusAndUpdatedAtBeforeOrderByUpdatedAtAsc(eq(FileStatus.DELETING), any(Instant.class)))
                .thenReturn(List.of(unfinishedDelete));

        int repaired = cleaner.runOnce();

        assertThat(repaired).isEqualTo(2);
        InOrder order = inOrder(storage, files);
        order.verify(storage).delete("u/upload-1");
        order.verify(files).delete(abandonedUpload);
        order.verify(storage).delete("u/delete-1");
        order.verify(files).delete(unfinishedDelete);
    }

    @Test
    void oneRowThatCannotBeCleanedDoesNotStopTheOthersAndKeepsItsRecordForTheNextRun() {
        FileMetadata broken = row("u/broken");
        FileMetadata healthy = row("u/healthy");
        when(files.findTop100ByStatusAndUpdatedAtBeforeOrderByUpdatedAtAsc(eq(FileStatus.UPLOADING), any(Instant.class)))
                .thenReturn(List.of(broken, healthy));
        doThrow(new StorageException("storage down", null)).when(storage).delete("u/broken");

        int repaired = cleaner.runOnce();

        assertThat(repaired).isEqualTo(1);
        verify(files, never()).delete(broken);     // the record stays, so the next run retries it
        verify(files).delete(healthy);
    }

    @Test
    void nothingStaleMeansNothingIsTouched() {
        assertThat(cleaner.runOnce()).isZero();

        verify(storage, never()).delete(any());
        verify(files, never()).delete(any(FileMetadata.class));
    }

    @Test
    void theScheduledEntryPointNeverThrowsEvenIfTheDatabaseIsDown() {
        when(files.findTop100ByStatusAndUpdatedAtBeforeOrderByUpdatedAtAsc(any(FileStatus.class), any(Instant.class)))
                .thenThrow(new IllegalStateException("database down"));

        cleaner.scheduledRun();   // would fail the test if it threw
    }
}
