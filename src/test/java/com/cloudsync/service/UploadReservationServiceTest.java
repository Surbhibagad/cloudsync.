package com.cloudsync.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cloudsync.entity.FileMetadata;
import com.cloudsync.entity.FileStatus;
import com.cloudsync.entity.User;
import com.cloudsync.exception.AuthenticationFailedException;
import com.cloudsync.exception.QuotaExceededException;
import com.cloudsync.repository.FileMetadataRepository;
import com.cloudsync.repository.UserRepository;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * The arithmetic of the quota check. The locking itself (SELECT ... FOR UPDATE) is done by the database
 * and is exercised against real PostgreSQL by scripts/storage-smoke-test.ps1 (parallel uploads).
 */
class UploadReservationServiceTest {

    private static final long QUOTA = 1000;

    private final UserRepository users = mock(UserRepository.class);
    private final FileMetadataRepository files = mock(FileMetadataRepository.class);
    private final UploadReservationService service = new UploadReservationService(users, files);

    private final UUID ownerId = UUID.randomUUID();
    private final User owner = new User("Ada", "ada@example.com", "hash");

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(owner, "id", ownerId);
        ReflectionTestUtils.setField(owner, "storageQuotaBytes", QUOTA);
        when(users.findByIdForUpdate(ownerId)).thenReturn(Optional.of(owner));
        when(files.save(any(FileMetadata.class))).thenAnswer(invocation -> invocation.getArgument(0));
    }

    private void alreadyCommitted(long bytes) {
        when(files.sumBytes(eq(ownerId), anyCollection())).thenReturn(bytes);
    }

    @Test
    void aFileThatFitsGetsAnUploadingRowThatReservesItsDeclaredSize() {
        alreadyCommitted(400);

        FileMetadata row = service.reserve(ownerId, "a.txt", "u/k", "text/plain", 500);

        assertThat(row.getStatus()).isEqualTo(FileStatus.UPLOADING);
        assertThat(row.getFileSize()).isEqualTo(500);
        assertThat(row.getObjectKey()).isEqualTo("u/k");
        assertThat(row.getSha256Hash()).isNull();   // not known until the bytes are stored
    }

    @Test
    void aFileThatExactlyFillsTheQuotaIsAccepted() {
        alreadyCommitted(400);

        assertThat(service.reserve(ownerId, "a.txt", "u/k", "text/plain", 600).getFileSize()).isEqualTo(600);
    }

    @Test
    void oneByteOverTheQuotaIsRefusedAndNoRowIsCreated() {
        alreadyCommitted(400);

        assertThatThrownBy(() -> service.reserve(ownerId, "a.txt", "u/k", "text/plain", 601))
                .isInstanceOf(QuotaExceededException.class)
                .hasMessageContaining("601")
                .hasMessageContaining("600");   // the bytes still available
        verify(files, never()).save(any());
    }

    @Test
    void aFullQuotaRefusesEvenASingleByte() {
        alreadyCommitted(QUOTA);

        assertThatThrownBy(() -> service.reserve(ownerId, "a.txt", "u/k", "text/plain", 1))
                .isInstanceOf(QuotaExceededException.class);
    }

    @Test
    void aUserAlreadyOverTheirQuotaHasZeroAvailableNotNegative() {
        alreadyCommitted(QUOTA + 500);   // for example after an administrator lowered the quota

        assertThatThrownBy(() -> service.reserve(ownerId, "a.txt", "u/k", "text/plain", 1))
                .isInstanceOf(QuotaExceededException.class)
                .hasMessageContaining("only 0 bytes");
    }

    @Test
    void bothFinishedFilesAndUploadsInProgressCountAgainstTheQuota() {
        alreadyCommitted(0);

        service.reserve(ownerId, "a.txt", "u/k", "text/plain", 10);

        ArgumentCaptor<Collection<FileStatus>> statuses = ArgumentCaptor.forClass(Collection.class);
        verify(files).sumBytes(eq(ownerId), statuses.capture());
        // UPLOADING rows are the reservations of parallel uploads. Counting them is what stops two
        // simultaneous uploads from both fitting into the same free space.
        assertThat(statuses.getValue()).containsExactlyInAnyOrder(FileStatus.UPLOADING, FileStatus.ACTIVE);
    }

    @Test
    void theUserRowIsLockedBeforeAnythingIsCounted() {
        alreadyCommitted(0);

        service.reserve(ownerId, "a.txt", "u/k", "text/plain", 10);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(users, files);
        order.verify(users).findByIdForUpdate(ownerId);
        order.verify(files).sumBytes(eq(ownerId), anyCollection());
        order.verify(files).save(any(FileMetadata.class));
    }

    @Test
    void aTokenForADeletedUserIsNotAuthenticated() {
        UUID unknown = UUID.randomUUID();
        when(users.findByIdForUpdate(unknown)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.reserve(unknown, "a.txt", "u/k", "text/plain", 1))
                .isInstanceOf(AuthenticationFailedException.class);
    }
}
