package com.cloudsync.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.cloudsync.dto.UsageByType;
import com.cloudsync.dto.UsageResponse;
import com.cloudsync.entity.FileStatus;
import com.cloudsync.entity.User;
import com.cloudsync.exception.AuthenticationFailedException;
import com.cloudsync.repository.FileMetadataRepository;
import com.cloudsync.repository.UserRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class UsageServiceTest {

    private final UserRepository users = mock(UserRepository.class);
    private final FileMetadataRepository files = mock(FileMetadataRepository.class);
    private final UsageService service = new UsageService(users, files);

    private final UUID ownerId = UUID.randomUUID();

    private User userWithQuota(long quota) {
        User user = new User("Ada", "ada@example.com", "hash");
        ReflectionTestUtils.setField(user, "id", ownerId);
        ReflectionTestUtils.setField(user, "storageQuotaBytes", quota);
        return user;
    }

    @Test
    void reportsUsedReservedAvailableAndPercent() {
        User user = userWithQuota(1000);
        when(users.findById(ownerId)).thenReturn(Optional.of(user));
        when(files.sumBytes(ownerId, List.of(FileStatus.ACTIVE))).thenReturn(300L);
        when(files.sumBytes(ownerId, List.of(FileStatus.UPLOADING))).thenReturn(100L);
        when(files.countByOwnerIdAndStatus(ownerId, FileStatus.ACTIVE)).thenReturn(7L);
        when(files.usageByContentType(ownerId, FileStatus.ACTIVE))
                .thenReturn(List.of(new UsageByType("application/pdf", 3L, 250L), new UsageByType("text/plain", 4L, 50L)));

        UsageResponse usage = service.usage(ownerId);

        assertThat(usage.usedBytes()).isEqualTo(300);
        assertThat(usage.reservedBytes()).isEqualTo(100);
        assertThat(usage.quotaBytes()).isEqualTo(1000);
        assertThat(usage.availableBytes()).isEqualTo(600);
        assertThat(usage.fileCount()).isEqualTo(7);
        assertThat(usage.percentUsed()).isEqualTo(40.0);
        assertThat(usage.byContentType()).hasSize(2);
        assertThat(usage.byContentType().get(0).contentType()).isEqualTo("application/pdf");
    }

    @Test
    void availableBytesNeverGoNegativeEvenIfTheQuotaWasLowered() {
        when(users.findById(ownerId)).thenReturn(Optional.of(userWithQuota(100)));
        when(files.sumBytes(ownerId, List.of(FileStatus.ACTIVE))).thenReturn(500L);
        when(files.sumBytes(ownerId, List.of(FileStatus.UPLOADING))).thenReturn(0L);

        UsageResponse usage = service.usage(ownerId);

        assertThat(usage.availableBytes()).isZero();
        assertThat(usage.percentUsed()).isEqualTo(500.0);
    }

    @Test
    void aZeroQuotaDoesNotDivideByZero() {
        when(users.findById(ownerId)).thenReturn(Optional.of(userWithQuota(0)));
        when(files.sumBytes(ownerId, List.of(FileStatus.ACTIVE))).thenReturn(0L);
        when(files.sumBytes(ownerId, List.of(FileStatus.UPLOADING))).thenReturn(0L);

        assertThat(service.usage(ownerId).percentUsed()).isZero();
    }

    @Test
    void anUnknownUserIsNotAuthenticated() {
        when(users.findById(ownerId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.usage(ownerId)).isInstanceOf(AuthenticationFailedException.class);
    }
}
