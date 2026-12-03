package com.cloudsync.service;

import com.cloudsync.dto.UsageByType;
import com.cloudsync.dto.UsageResponse;
import com.cloudsync.entity.FileStatus;
import com.cloudsync.entity.User;
import com.cloudsync.exception.AuthenticationFailedException;
import com.cloudsync.repository.FileMetadataRepository;
import com.cloudsync.repository.UserRepository;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** File size reporting: how much of the quota the caller uses, in total and per content type. */
@Service
public class UsageService {

    private final UserRepository users;
    private final FileMetadataRepository files;

    public UsageService(UserRepository users, FileMetadataRepository files) {
        this.users = users;
        this.files = files;
    }

    public UsageResponse usage(UUID ownerId) {
        User user = users.findById(ownerId)
                .orElseThrow(() -> new AuthenticationFailedException("Authentication required"));

        long used = files.sumBytes(ownerId, List.of(FileStatus.ACTIVE));
        long reserved = files.sumBytes(ownerId, List.of(FileStatus.UPLOADING));
        long quota = user.getStorageQuotaBytes();
        long available = Math.max(0, quota - used - reserved);
        double percent = quota == 0 ? 0.0 : Math.round((used + reserved) * 1000.0 / quota) / 10.0;
        List<UsageByType> byType = files.usageByContentType(ownerId, FileStatus.ACTIVE);

        return new UsageResponse(used, reserved, quota, available,
                files.countByOwnerIdAndStatus(ownerId, FileStatus.ACTIVE), percent, byType);
    }
}
