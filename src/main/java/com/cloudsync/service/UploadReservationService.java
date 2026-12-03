package com.cloudsync.service;

import com.cloudsync.entity.FileMetadata;
import com.cloudsync.entity.FileStatus;
import com.cloudsync.entity.User;
import com.cloudsync.exception.AuthenticationFailedException;
import com.cloudsync.exception.QuotaExceededException;
import com.cloudsync.repository.FileMetadataRepository;
import com.cloudsync.repository.UserRepository;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reserves space for an upload: the ONE place where the quota is checked.
 *
 * <p><b>The race it prevents.</b> Imagine a user with 100 MB free who starts two 80 MB uploads at
 * the same moment. If each request first reads "used bytes" and then inserts its row, both read the
 * same number, both see enough space, and the user ends up 60 MB over quota. A check followed by an
 * insert is not atomic.
 *
 * <p><b>The fix.</b> Everything below runs in one short database transaction that starts by locking
 * the user's row ({@code SELECT ... FOR UPDATE}). A second upload by the same user waits at that line
 * until the first transaction commits, and then sees the first one's reserved bytes when it sums the
 * usage. Uploads by different users do not wait for each other, and nothing is locked while bytes
 * are being transferred, only for the few milliseconds of this method.
 *
 * <p>This is a separate bean (and not a method of FileService) on purpose: Spring applies
 * {@code @Transactional} through a proxy, and a method that calls another method of its own class
 * bypasses the proxy, so the annotation would silently do nothing.
 */
@Service
public class UploadReservationService {

    /** Space counts against the quota while a file is being uploaded (reserved) and once it is finished. */
    private static final List<FileStatus> COUNTED = List.of(FileStatus.UPLOADING, FileStatus.ACTIVE);

    private final UserRepository users;
    private final FileMetadataRepository files;

    public UploadReservationService(UserRepository users, FileMetadataRepository files) {
        this.users = users;
        this.files = files;
    }

    /**
     * Checks the quota and inserts the UPLOADING row in one atomic step.
     *
     * @return the new row (status UPLOADING, file_size = the declared size)
     * @throws QuotaExceededException if the file does not fit
     */
    @Transactional
    public FileMetadata reserve(UUID ownerId, String filename, String objectKey, String contentType, long size) {
        User owner = users.findByIdForUpdate(ownerId)
                .orElseThrow(() -> new AuthenticationFailedException("Authentication required"));

        long committed = files.sumBytes(ownerId, COUNTED);
        long available = Math.max(0, owner.getStorageQuotaBytes() - committed);
        if (size > available) {
            throw new QuotaExceededException(
                    "Storage quota exceeded: the file is " + size + " bytes but only " + available + " bytes are available");
        }
        return files.save(new FileMetadata(owner, filename, objectKey, contentType, size));
    }
}
