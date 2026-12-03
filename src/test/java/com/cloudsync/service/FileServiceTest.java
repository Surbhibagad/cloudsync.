package com.cloudsync.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.cloudsync.config.UploadProperties;
import com.cloudsync.dto.FileResponse;
import com.cloudsync.dto.FileSearchRequest;
import com.cloudsync.dto.PageResponse;
import com.cloudsync.entity.FileMetadata;
import com.cloudsync.entity.FileStatus;
import com.cloudsync.entity.User;
import com.cloudsync.exception.FileTooLargeException;
import com.cloudsync.exception.InvalidRequestException;
import com.cloudsync.exception.ResourceNotFoundException;
import com.cloudsync.exception.StorageException;
import com.cloudsync.exception.UnsupportedFileTypeException;
import com.cloudsync.repository.FileMetadataRepository;
import com.cloudsync.repository.UserRepository;
import com.cloudsync.storage.StorageService;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.unit.DataSize;

/**
 * Unit tests of the file rules. Repositories and storage are mocks, so no database or MinIO is needed.
 * The tests concentrate on the things that must never go wrong: ownership, validation, and cleanup
 * when storage or the database fails half way.
 */
class FileServiceTest {

    private final FileMetadataRepository files = mock(FileMetadataRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final StorageService storage = mock(StorageService.class);
    private final UploadProperties properties = new UploadProperties(
            DataSize.ofMegabytes(1), Duration.ofHours(1), Duration.ofMinutes(2), Duration.ofMinutes(10));

    private final FileService service = new FileService(files, users, storage, properties);

    private final UUID ownerId = UUID.randomUUID();
    private final User owner = new User("Ada Lovelace", "ada@example.com", "hash");

    /** The status each saved row had AT THE MOMENT of the save call (the same object is mutated later). */
    private final List<FileStatus> statusAtEachSave = new ArrayList<>();
    private final List<String> nameAtEachSave = new ArrayList<>();

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(owner, "id", ownerId);
        when(users.findById(ownerId)).thenReturn(Optional.of(owner));
        when(files.save(any(FileMetadata.class))).thenAnswer(invocation -> {
            FileMetadata file = invocation.getArgument(0);
            statusAtEachSave.add(file.getStatus());
            nameAtEachSave.add(file.getOriginalFilename());
            if (file.getId() == null) {
                ReflectionTestUtils.setField(file, "id", UUID.randomUUID());
                ReflectionTestUtils.setField(file, "createdAt", Instant.parse("2026-12-02T10:00:00Z"));
            }
            return file;
        });
    }

    // ------------------------------------------------------------ helpers

    /** Makes the mocked storage behave like a real one: it reads the whole stream it is given. */
    private void storageConsumesTheStream() {
        doAnswer(invocation -> {
            InputStream in = invocation.getArgument(1);
            in.readAllBytes();
            return null;
        }).when(storage).store(anyString(), any(InputStream.class), anyLong(), anyString());
    }

    private static String sha256(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    private static MockMultipartFile upload(String filename, byte[] content) {
        return new MockMultipartFile("file", filename, "application/octet-stream", content);
    }

    private FileMetadata activeFile(UUID fileId) {
        FileMetadata file = new FileMetadata(owner, "notes.txt", ownerId + "/obj-" + fileId, "text/plain");
        file.markActive(11, "a".repeat(64));
        ReflectionTestUtils.setField(file, "id", fileId);
        ReflectionTestUtils.setField(file, "createdAt", Instant.parse("2026-12-02T10:00:00Z"));
        return file;
    }

    private static FileSearchRequest query(String sort) {
        return new FileSearchRequest(null, null, null, null, null, null, null, null, sort);
    }

    // ------------------------------------------------------------ upload: success

    @Test
    void uploadStoresTheBytesRecordsSizeAndHashAndGeneratesTheObjectKeyItself() throws Exception {
        storageConsumesTheStream();
        byte[] content = "hello world".getBytes(StandardCharsets.UTF_8);

        FileResponse response = service.upload(ownerId, upload("notes.txt", content));

        assertThat(response.originalFilename()).isEqualTo("notes.txt");
        assertThat(response.contentType()).isEqualTo("text/plain");
        assertThat(response.sizeBytes()).isEqualTo(content.length);
        assertThat(response.sha256()).isEqualTo(sha256(content));

        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(storage).store(key.capture(), any(InputStream.class), eq((long) content.length), eq("text/plain"));
        assertThat(key.getValue()).matches(ownerId + "/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
        assertThat(key.getValue()).doesNotContain("notes");
    }

    @Test
    void theRowExistsAsUploadingBeforeAnyByteIsStoredAndBecomesActiveAfterwards() {
        storageConsumesTheStream();

        service.upload(ownerId, upload("notes.txt", "hello".getBytes(StandardCharsets.UTF_8)));

        assertThat(statusAtEachSave).containsExactly(FileStatus.UPLOADING, FileStatus.ACTIVE);
        InOrder order = inOrder(files, storage);
        order.verify(files).save(any(FileMetadata.class));                                   // 1. row
        order.verify(storage).store(anyString(), any(InputStream.class), anyLong(), anyString()); // 2. bytes
        order.verify(files).save(any(FileMetadata.class));                                   // 3. activate
    }

    @Test
    void theClientsContentTypeIsIgnoredAndTheServerDecides() {
        storageConsumesTheStream();
        MockMultipartFile lying = new MockMultipartFile("file", "notes.txt", "text/html", "hello".getBytes(StandardCharsets.UTF_8));

        FileResponse response = service.upload(ownerId, lying);

        assertThat(response.contentType()).isEqualTo("text/plain");
    }

    @Test
    void aPathTraversalFileNameIsReducedToItsLastSegmentAndNeverReachesTheObjectKey() {
        storageConsumesTheStream();

        FileResponse response = service.upload(ownerId, upload("../../etc/passwd.txt", "root".getBytes(StandardCharsets.UTF_8)));

        assertThat(response.originalFilename()).isEqualTo("passwd.txt");
        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(storage).store(key.capture(), any(InputStream.class), anyLong(), anyString());
        assertThat(key.getValue()).doesNotContain("..").doesNotContain("passwd").startsWith(ownerId + "/");
    }

    // ------------------------------------------------------------ upload: validation (nothing is touched)

    @Test
    void anEmptyFileIsRejected() {
        assertThatThrownBy(() -> service.upload(ownerId, upload("empty.txt", new byte[0])))
                .isInstanceOf(InvalidRequestException.class);
        verifyNoInteractions(storage);
        verify(files, never()).save(any());
    }

    @Test
    void aFileAboveTheLimitIsRejectedBeforeAnythingIsStored() {
        byte[] tooBig = new byte[1024 * 1024 + 1];
        java.util.Arrays.fill(tooBig, (byte) 'a');

        assertThatThrownBy(() -> service.upload(ownerId, upload("big.txt", tooBig)))
                .isInstanceOf(FileTooLargeException.class);
        verifyNoInteractions(storage);
        verify(files, never()).save(any());
    }

    @Test
    void aFileExactlyAtTheLimitIsAccepted() {
        storageConsumesTheStream();
        byte[] atLimit = new byte[1024 * 1024];
        java.util.Arrays.fill(atLimit, (byte) 'a');

        FileResponse response = service.upload(ownerId, upload("limit.txt", atLimit));

        assertThat(response.sizeBytes()).isEqualTo(atLimit.length);
    }

    @Test
    void aForbiddenFileTypeIsRejectedBeforeAnythingIsStored() {
        assertThatThrownBy(() -> service.upload(ownerId, upload("virus.exe", new byte[] {'M', 'Z', 1, 2})))
                .isInstanceOf(UnsupportedFileTypeException.class);
        verifyNoInteractions(storage);
        verify(files, never()).save(any());
    }

    @Test
    void aFileWhoseContentDoesNotMatchItsExtensionIsRejected() {
        assertThatThrownBy(() -> service.upload(ownerId, upload("photo.png", "this is just text".getBytes(StandardCharsets.UTF_8))))
                .isInstanceOf(UnsupportedFileTypeException.class);
        verifyNoInteractions(storage);
        verify(files, never()).save(any());
    }

    // ------------------------------------------------------------ upload: failures and cleanup

    @Test
    void whenStorageFailsTheObjectAndTheRowAreRemovedAndTheErrorIsReported() {
        doThrow(new StorageException("File storage is temporarily unavailable", null))
                .when(storage).store(anyString(), any(InputStream.class), anyLong(), anyString());

        assertThatThrownBy(() -> service.upload(ownerId, upload("notes.txt", "hello".getBytes(StandardCharsets.UTF_8))))
                .isInstanceOf(StorageException.class);

        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(storage).delete(key.capture());                       // a partial object may exist
        ArgumentCaptor<FileMetadata> row = ArgumentCaptor.forClass(FileMetadata.class);
        verify(files).delete(row.capture());                         // and the row must not stay
        assertThat(row.getValue().getObjectKey()).isEqualTo(key.getValue());
        assertThat(statusAtEachSave).containsExactly(FileStatus.UPLOADING);   // never became ACTIVE
    }

    @Test
    void whenTheDatabaseFailsAfterTheBytesWereStoredTheObjectIsRemoved() {
        storageConsumesTheStream();
        List<Integer> calls = new ArrayList<>();
        // doAnswer(...).when(mock) replaces the stub from setUp() WITHOUT calling it. Writing
        // when(files.save(any())) again would run the old answer with a null argument.
        doAnswer(invocation -> {
            FileMetadata file = invocation.getArgument(0);
            calls.add(1);
            if (calls.size() == 1) {
                ReflectionTestUtils.setField(file, "id", UUID.randomUUID());
                return file;
            }
            throw new DataAccessResourceFailureException("database is down");
        }).when(files).save(any(FileMetadata.class));

        assertThatThrownBy(() -> service.upload(ownerId, upload("notes.txt", "hello".getBytes(StandardCharsets.UTF_8))))
                .isInstanceOf(DataAccessResourceFailureException.class);

        verify(storage).delete(anyString());   // no orphaned object is left behind
        verify(files).delete(any(FileMetadata.class));
    }

    @Test
    void ifTheCleanupItselfFailsTheOriginalErrorIsStillReportedAndTheRowStaysForTheCleanupJob() {
        doThrow(new StorageException("original problem", null))
                .when(storage).store(anyString(), any(InputStream.class), anyLong(), anyString());
        doThrow(new StorageException("cleanup problem", null)).when(storage).delete(anyString());

        assertThatThrownBy(() -> service.upload(ownerId, upload("notes.txt", "hello".getBytes(StandardCharsets.UTF_8))))
                .isInstanceOf(StorageException.class)
                .hasMessage("original problem");

        verify(files, never()).delete(any(FileMetadata.class));   // the UPLOADING row remains, so the cleaner can find it
    }

    @Test
    void ifStorageStoresFewerBytesThanPromisedTheUploadIsTreatedAsFailed() {
        // This storage mock does not read the stream at all, so zero bytes were transferred.
        assertThatThrownBy(() -> service.upload(ownerId, upload("notes.txt", "hello".getBytes(StandardCharsets.UTF_8))))
                .isInstanceOf(StorageException.class);

        verify(storage).delete(anyString());
        verify(files).delete(any(FileMetadata.class));
        assertThat(statusAtEachSave).containsExactly(FileStatus.UPLOADING);
    }

    // ------------------------------------------------------------ metadata and download: ownership

    @Test
    void metadataOfYourOwnFileIsReturned() {
        UUID fileId = UUID.randomUUID();
        when(files.findByIdAndOwnerIdAndStatus(fileId, ownerId, FileStatus.ACTIVE)).thenReturn(Optional.of(activeFile(fileId)));

        FileResponse response = service.getMetadata(ownerId, fileId);

        assertThat(response.id()).isEqualTo(fileId);
        assertThat(response.originalFilename()).isEqualTo("notes.txt");
    }

    @Test
    void metadataOfAFileThatBelongsToSomeoneElseLooksExactlyLikeAMissingFile() {
        UUID fileId = UUID.randomUUID();
        UUID attacker = UUID.randomUUID();
        // The file exists for its owner. The repository finds nothing for the attacker's id.
        when(files.findByIdAndOwnerIdAndStatus(fileId, ownerId, FileStatus.ACTIVE)).thenReturn(Optional.of(activeFile(fileId)));
        when(files.findByIdAndOwnerIdAndStatus(fileId, attacker, FileStatus.ACTIVE)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getMetadata(attacker, fileId))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessage("File not found");
    }

    @Test
    void downloadingSomeoneElsesFileNeverTouchesStorage() {
        UUID fileId = UUID.randomUUID();
        UUID attacker = UUID.randomUUID();
        when(files.findByIdAndOwnerIdAndStatus(fileId, attacker, FileStatus.ACTIVE)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.download(attacker, fileId)).isInstanceOf(ResourceNotFoundException.class);

        verifyNoInteractions(storage);
    }

    @Test
    void downloadOpensTheStoredObjectOfYourOwnFile() throws Exception {
        UUID fileId = UUID.randomUUID();
        FileMetadata file = activeFile(fileId);
        when(files.findByIdAndOwnerIdAndStatus(fileId, ownerId, FileStatus.ACTIVE)).thenReturn(Optional.of(file));
        InputStream bytes = new ByteArrayInputStream("hello world".getBytes(StandardCharsets.UTF_8));
        when(storage.open(file.getObjectKey())).thenReturn(bytes);

        FileDownload download = service.download(ownerId, fileId);

        assertThat(download.filename()).isEqualTo("notes.txt");
        assertThat(download.contentType()).isEqualTo("text/plain");
        assertThat(download.sizeBytes()).isEqualTo(11);
        assertThat(download.content()).isSameAs(bytes);
    }

    // ------------------------------------------------------------ delete

    @Test
    void deleteHidesTheFileFirstThenRemovesTheObjectThenTheRow() {
        UUID fileId = UUID.randomUUID();
        FileMetadata file = activeFile(fileId);
        when(files.findByIdAndOwnerIdAndStatus(fileId, ownerId, FileStatus.ACTIVE)).thenReturn(Optional.of(file));

        service.delete(ownerId, fileId);

        assertThat(statusAtEachSave).containsExactly(FileStatus.DELETING);
        InOrder order = inOrder(files, storage);
        order.verify(files).save(file);
        order.verify(storage).delete(file.getObjectKey());
        order.verify(files).delete(file);
    }

    @Test
    void ifStorageFailsDuringDeleteTheUserStillSeesSuccessAndTheRowStaysForTheCleanupJob() {
        UUID fileId = UUID.randomUUID();
        FileMetadata file = activeFile(fileId);
        when(files.findByIdAndOwnerIdAndStatus(fileId, ownerId, FileStatus.ACTIVE)).thenReturn(Optional.of(file));
        doThrow(new StorageException("storage down", null)).when(storage).delete(file.getObjectKey());

        service.delete(ownerId, fileId);   // must not throw

        assertThat(statusAtEachSave).containsExactly(FileStatus.DELETING);   // already invisible to the user
        verify(files, never()).delete(any(FileMetadata.class));              // the cleaner will finish it
    }

    @Test
    void deletingSomeoneElsesFileChangesNothing() {
        UUID fileId = UUID.randomUUID();
        UUID attacker = UUID.randomUUID();
        when(files.findByIdAndOwnerIdAndStatus(fileId, attacker, FileStatus.ACTIVE)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.delete(attacker, fileId)).isInstanceOf(ResourceNotFoundException.class);

        verify(files, never()).save(any());
        verify(files, never()).delete(any(FileMetadata.class));
        verifyNoInteractions(storage);
    }

    // ------------------------------------------------------------ list, search, filter, paging, sorting

    @SuppressWarnings("unchecked")
    private Pageable listAndCapturePageable(FileSearchRequest request) {
        FileMetadata file = activeFile(UUID.randomUUID());
        when(files.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(file), PageRequest.of(0, 20), 41));
        service.list(ownerId, request);
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(files).findAll(any(Specification.class), pageable.capture());
        return pageable.getValue();
    }

    @Test
    void listDefaultsToTheFirstTwentyNewestFirstWithTheIdAsTieBreaker() {
        Pageable pageable = listAndCapturePageable(query(null));

        assertThat(pageable.getPageNumber()).isZero();
        assertThat(pageable.getPageSize()).isEqualTo(20);
        List<Sort.Order> orders = pageable.getSort().toList();
        assertThat(orders).hasSize(2);
        assertThat(orders.get(0).getProperty()).isEqualTo("createdAt");
        assertThat(orders.get(0).getDirection()).isEqualTo(Sort.Direction.DESC);
        assertThat(orders.get(1).getProperty()).isEqualTo("id");
    }

    @Test
    void publicSortNamesAreMappedToEntityProperties() {
        Pageable bySize = listAndCapturePageable(query("sizeBytes,asc"));
        assertThat(bySize.getSort().toList().get(0).getProperty()).isEqualTo("fileSize");
        assertThat(bySize.getSort().toList().get(0).getDirection()).isEqualTo(Sort.Direction.ASC);
    }

    @Test
    void sortingByNameIsCaseInsensitive() {
        Pageable byName = listAndCapturePageable(query("originalFilename,desc"));

        Sort.Order order = byName.getSort().toList().get(0);
        assertThat(order.getProperty()).isEqualTo("originalFilename");
        assertThat(order.isIgnoreCase()).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void listReturnsTheFilesWithPagingInformation() {
        FileMetadata file = activeFile(UUID.randomUUID());
        when(files.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(file), PageRequest.of(1, 20), 41));

        PageResponse<FileResponse> page = service.list(ownerId,
                new FileSearchRequest("note", "text/plain", 1L, 100L, null, null, 1, 20, null));

        assertThat(page.content()).hasSize(1);
        assertThat(page.content().get(0).originalFilename()).isEqualTo("notes.txt");
        assertThat(page.page()).isEqualTo(1);
        assertThat(page.size()).isEqualTo(20);
        assertThat(page.totalElements()).isEqualTo(41);
        assertThat(page.totalPages()).isEqualTo(3);
    }

    @Test
    void invalidListParametersAreRejectedWithAClearMessage() {
        assertInvalid(new FileSearchRequest(null, null, null, null, null, null, -1, null, null), "page");
        assertInvalid(new FileSearchRequest(null, null, null, null, null, null, null, 0, null), "size");
        assertInvalid(new FileSearchRequest(null, null, null, null, null, null, null, 101, null), "size");
        assertInvalid(new FileSearchRequest(null, null, -5L, null, null, null, null, null, null), "minSize");
        assertInvalid(new FileSearchRequest(null, null, 10L, 5L, null, null, null, null, null), "minSize");
        assertInvalid(new FileSearchRequest(null, null, null, null,
                Instant.parse("2026-12-02T00:00:00Z"), Instant.parse("2026-12-01T00:00:00Z"), null, null, null), "from");
        assertInvalid(new FileSearchRequest("x".repeat(101), null, null, null, null, null, null, null, null), "q");
    }

    @Test
    void sortingByAnUnknownFieldOrDirectionIsRejected() {
        assertInvalid(query("passwordHash,asc"), "Cannot sort");
        assertInvalid(query("owner,asc"), "Cannot sort");
        assertInvalid(query("uploadedAt,sideways"), "direction");
        assertInvalid(query("uploadedAt,asc,extra"), "sort must");
    }

    private void assertInvalid(FileSearchRequest request, String messagePart) {
        assertThatThrownBy(() -> service.list(ownerId, request))
                .as(messagePart)
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining(messagePart);
    }
}
