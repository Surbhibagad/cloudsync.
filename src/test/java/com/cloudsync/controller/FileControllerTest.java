package com.cloudsync.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudsync.config.ClockConfig;
import com.cloudsync.config.JwtConfig;
import com.cloudsync.dto.DuplicateGroup;
import com.cloudsync.dto.FileResponse;
import com.cloudsync.dto.FileSearchRequest;
import com.cloudsync.dto.PageResponse;
import com.cloudsync.dto.UploadResponse;
import com.cloudsync.entity.Role;
import com.cloudsync.exception.FileTooLargeException;
import com.cloudsync.exception.QuotaExceededException;
import com.cloudsync.exception.ResourceNotFoundException;
import com.cloudsync.exception.StorageException;
import com.cloudsync.exception.UnsupportedFileTypeException;
import com.cloudsync.security.JsonAccessDeniedHandler;
import com.cloudsync.security.JsonAuthenticationEntryPoint;
import com.cloudsync.security.SecurityConfig;
import com.cloudsync.security.TokenService;
import com.cloudsync.service.FileDownload;
import com.cloudsync.service.FileService;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.multipart.MultipartFile;

/**
 * Runs the real Spring Security chain (real signed tokens) and the real exception handler in front of
 * FileController. Only FileService is mocked, so no database or storage is needed. These tests check
 * the HTTP contract: status codes, headers, JSON shapes, and that the caller's identity comes from the
 * token and nowhere else.
 */
@WebMvcTest(FileController.class)
@Import({SecurityConfig.class, JwtConfig.class, ClockConfig.class,
        JsonAuthenticationEntryPoint.class, JsonAccessDeniedHandler.class, TokenService.class})
@TestPropertySource(properties = {
        "cloudsync.security.jwt.secret=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
        "cloudsync.security.jwt.expiration-minutes=60",
        "cloudsync.security.jwt.issuer=cloudsync-test",
        "cloudsync.cors.allowed-origins=http://localhost:5500"
})
class FileControllerTest {

    private static final String FILES = "/api/v1/files";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private TokenService tokenService;

    @MockitoBean
    private FileService fileService;

    private final UUID userId = UUID.randomUUID();
    private final UUID fileId = UUID.randomUUID();

    private String bearer() {
        return "Bearer " + tokenService.issue(userId, Role.USER).value();
    }

    private FileResponse sample() {
        return new FileResponse(fileId, "notes.txt", "text/plain", 11, "a".repeat(64), Instant.parse("2026-12-02T10:00:00Z"));
    }

    private UploadResponse sampleUpload(UUID duplicateOf) {
        return UploadResponse.of(sample(), duplicateOf);
    }

    private static MockMultipartFile filePart() {
        return new MockMultipartFile("file", "notes.txt", "text/plain", "hello world".getBytes(StandardCharsets.UTF_8));
    }

    // ================= authentication is required everywhere =================

    @Test
    void everyFileEndpointRejectsRequestsWithoutAToken() throws Exception {
        mockMvc.perform(get(FILES)).andExpect(status().isUnauthorized());
        mockMvc.perform(get(FILES + "/" + fileId)).andExpect(status().isUnauthorized());
        mockMvc.perform(get(FILES + "/" + fileId + "/download")).andExpect(status().isUnauthorized());
        mockMvc.perform(delete(FILES + "/" + fileId)).andExpect(status().isUnauthorized());
        mockMvc.perform(multipart(FILES).file(filePart()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));

        verifyNoInteractions(fileService);
    }

    // ================= upload =================

    @Test
    void uploadReturns201WithALocationHeaderAndTheMetadata() throws Exception {
        when(fileService.upload(eq(userId), any(MultipartFile.class))).thenReturn(sampleUpload(null));

        mockMvc.perform(multipart(FILES).file(filePart()).header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.LOCATION, "/api/v1/files/" + fileId))
                .andExpect(jsonPath("$.id").value(fileId.toString()))
                .andExpect(jsonPath("$.originalFilename").value("notes.txt"))
                .andExpect(jsonPath("$.sizeBytes").value(11))
                .andExpect(jsonPath("$.objectKey").doesNotExist())
                .andExpect(jsonPath("$.ownerId").doesNotExist());
    }

    @Test
    void theOwnerIsAlwaysTheTokenUserEvenIfTheRequestClaimsAnotherId() throws Exception {
        UUID someoneElse = UUID.randomUUID();
        when(fileService.upload(eq(userId), any(MultipartFile.class))).thenReturn(sampleUpload(null));

        mockMvc.perform(multipart(FILES).file(filePart())
                        .param("ownerId", someoneElse.toString())
                        .param("userId", someoneElse.toString())
                        .header("X-User-Id", someoneElse.toString())
                        .header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isCreated());

        verify(fileService).upload(eq(userId), any(MultipartFile.class));
        verify(fileService, never()).upload(eq(someoneElse), any(MultipartFile.class));
    }

    @Test
    void uploadWithoutAFilePartIsABadRequest() throws Exception {
        MockMultipartFile wrongName = new MockMultipartFile("document", "notes.txt", "text/plain", new byte[] {1});

        mockMvc.perform(multipart(FILES).file(wrongName).header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.error.message").value("Required part 'file' is missing"));
    }

    @Test
    void uploadWithAJsonBodyInsteadOfMultipartIsUnsupportedMediaType() throws Exception {
        mockMvc.perform(post(FILES).contentType(MediaType.APPLICATION_JSON).content("{}")
                        .header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.error.code").value("UNSUPPORTED_MEDIA_TYPE"));
    }

    @Test
    void aTooLargeFileIsAnswered413() throws Exception {
        when(fileService.upload(eq(userId), any(MultipartFile.class)))
                .thenThrow(new FileTooLargeException("The file is larger than the maximum of 100 MB"));

        mockMvc.perform(multipart(FILES).file(filePart()).header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.error.code").value("FILE_TOO_LARGE"));
    }

    @Test
    void aForbiddenFileTypeIsAnswered415() throws Exception {
        when(fileService.upload(eq(userId), any(MultipartFile.class)))
                .thenThrow(new UnsupportedFileTypeException("This file type is not allowed"));

        mockMvc.perform(multipart(FILES).file(filePart()).header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.error.code").value("UNSUPPORTED_FILE_TYPE"));
    }

    @Test
    void aStorageOutageIsAnswered503WithoutLeakingInternalDetails() throws Exception {
        when(fileService.upload(eq(userId), any(MultipartFile.class)))
                .thenThrow(new StorageException("File storage is temporarily unavailable",
                        new RuntimeException("connect to minio-host:9000 with key AKIA-SECRET failed")));

        String body = mockMvc.perform(multipart(FILES).file(filePart()).header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("STORAGE_UNAVAILABLE"))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("minio-host").doesNotContain("AKIA-SECRET");
    }

    // ================= metadata =================

    @Test
    void metadataReturnsTheFile() throws Exception {
        when(fileService.getMetadata(userId, fileId)).thenReturn(sample());

        mockMvc.perform(get(FILES + "/" + fileId).header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(fileId.toString()))
                .andExpect(jsonPath("$.sha256").value("a".repeat(64)));
    }

    @Test
    void aMissingOrForeignFileIsAnswered404InTheStandardFormat() throws Exception {
        when(fileService.getMetadata(userId, fileId)).thenThrow(new ResourceNotFoundException("File not found"));

        mockMvc.perform(get(FILES + "/" + fileId).header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.error.message").value("File not found"));
    }

    @Test
    void aFileIdThatIsNotAUuidIsABadRequestAndNeverReachesTheService() throws Exception {
        mockMvc.perform(get(FILES + "/not-a-uuid").header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.error.message").value("Invalid value for parameter 'id'"));

        verifyNoInteractions(fileService);
    }

    // ================= download =================

    @Test
    void downloadStreamsTheBytesAsAnAttachmentWithSafeHeaders() throws Exception {
        byte[] bytes = "hello world".getBytes(StandardCharsets.UTF_8);
        when(fileService.download(userId, fileId))
                .thenReturn(new FileDownload("notes.txt", "text/plain", bytes.length, new ByteArrayInputStream(bytes)));

        mockMvc.perform(get(FILES + "/" + fileId + "/download").header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isOk())
                .andExpect(content().bytes(bytes))
                .andExpect(result -> assertThat(result.getResponse().getContentType()).startsWith("text/plain"))
                .andExpect(header().longValue(HttpHeaders.CONTENT_LENGTH, bytes.length))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(result -> assertThat(result.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                        .startsWith("attachment;")
                        .contains("notes.txt"));
    }

    @Test
    void downloadingAMissingOrForeignFileGivesAJsonErrorAndNoFileHeaders() throws Exception {
        when(fileService.download(userId, fileId)).thenThrow(new ResourceNotFoundException("File not found"));

        mockMvc.perform(get(FILES + "/" + fileId + "/download").header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"))
                .andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION));
    }

    // ================= delete =================

    @Test
    void deleteAnswers204AndUsesTheTokenUser() throws Exception {
        mockMvc.perform(delete(FILES + "/" + fileId).header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));

        verify(fileService).delete(userId, fileId);
    }

    @Test
    void deletingAMissingOrForeignFileIsAnswered404() throws Exception {
        org.mockito.Mockito.doThrow(new ResourceNotFoundException("File not found"))
                .when(fileService).delete(userId, fileId);

        mockMvc.perform(delete(FILES + "/" + fileId).header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
    }

    // ================= list / search / filter / paging / sorting =================

    @Test
    void listPassesEveryParameterToTheServiceAndReturnsThePage() throws Exception {
        when(fileService.list(eq(userId), any(FileSearchRequest.class)))
                .thenReturn(new PageResponse<>(List.of(sample()), 2, 5, 11, 3));

        mockMvc.perform(get(FILES).header(HttpHeaders.AUTHORIZATION, bearer())
                        .param("q", "report")
                        .param("contentType", "image/*")
                        .param("minSize", "10")
                        .param("maxSize", "1000")
                        .param("from", "2026-12-01T00:00:00Z")
                        .param("to", "2026-12-31T23:59:59Z")
                        .param("page", "2")
                        .param("size", "5")
                        .param("sort", "sizeBytes,asc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].originalFilename").value("notes.txt"))
                .andExpect(jsonPath("$.page").value(2))
                .andExpect(jsonPath("$.size").value(5))
                .andExpect(jsonPath("$.totalElements").value(11))
                .andExpect(jsonPath("$.totalPages").value(3));

        ArgumentCaptor<FileSearchRequest> captor = ArgumentCaptor.forClass(FileSearchRequest.class);
        verify(fileService).list(eq(userId), captor.capture());
        FileSearchRequest request = captor.getValue();
        assertThat(request.q()).isEqualTo("report");
        assertThat(request.contentType()).isEqualTo("image/*");
        assertThat(request.minSize()).isEqualTo(10L);
        assertThat(request.maxSize()).isEqualTo(1000L);
        assertThat(request.from()).isEqualTo(Instant.parse("2026-12-01T00:00:00Z"));
        assertThat(request.to()).isEqualTo(Instant.parse("2026-12-31T23:59:59Z"));
        assertThat(request.page()).isEqualTo(2);
        assertThat(request.size()).isEqualTo(5);
        assertThat(request.sort()).isEqualTo("sizeBytes,asc");
    }

    @Test
    void listWithoutParametersLeavesEverythingUnspecified() throws Exception {
        when(fileService.list(eq(userId), any(FileSearchRequest.class)))
                .thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        mockMvc.perform(get(FILES).header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty());

        ArgumentCaptor<FileSearchRequest> captor = ArgumentCaptor.forClass(FileSearchRequest.class);
        verify(fileService).list(eq(userId), captor.capture());
        assertThat(captor.getValue()).isEqualTo(new FileSearchRequest(null, null, null, null, null, null, null, null, null));
    }

    @Test
    void anUnparsableDateIsABadRequest() throws Exception {
        mockMvc.perform(get(FILES).header(HttpHeaders.AUTHORIZATION, bearer()).param("from", "yesterday"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));

        verifyNoInteractions(fileService);
    }

    // ================= duplicates, quota, streaming =================

    @Test
    void theUploadResponseTellsTheClientAboutADuplicate() throws Exception {
        UUID older = UUID.randomUUID();
        when(fileService.upload(eq(userId), any(MultipartFile.class))).thenReturn(sampleUpload(older));

        mockMvc.perform(multipart(FILES).file(filePart()).header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.duplicate").value(true))
                .andExpect(jsonPath("$.duplicateOf").value(older.toString()))
                .andExpect(jsonPath("$.id").value(fileId.toString()));
    }

    @Test
    void anUploadOverTheQuotaIsAnswered422() throws Exception {
        when(fileService.upload(eq(userId), any(MultipartFile.class)))
                .thenThrow(new QuotaExceededException("Storage quota exceeded: the file is 5 bytes but only 0 bytes are available"));

        mockMvc.perform(multipart(FILES).file(filePart()).header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("QUOTA_EXCEEDED"));
    }

    @Test
    void theDuplicatesEndpointReturnsTheCallersGroups() throws Exception {
        when(fileService.listDuplicates(userId)).thenReturn(List.of(
                new DuplicateGroup("c".repeat(64), 100, 2, 100, List.of(sample(), sample()))));

        mockMvc.perform(get(FILES + "/duplicates").header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].fileCount").value(2))
                .andExpect(jsonPath("$[0].wastedBytes").value(100))
                .andExpect(jsonPath("$[0].files.length()").value(2));
    }

    @Test
    void theDuplicatesPathIsNotMistakenForAFileId() throws Exception {
        when(fileService.listDuplicates(userId)).thenReturn(List.of());

        mockMvc.perform(get(FILES + "/duplicates").header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isOk());

        verify(fileService, never()).getMetadata(any(), any());
    }

    @Test
    void aStreamedUploadPassesTheRawBodyTheDeclaredLengthAndTheTokenUser() throws Exception {
        byte[] body = "raw file content".getBytes(StandardCharsets.UTF_8);
        when(fileService.uploadStream(eq(userId), eq("backup.txt"), eq((long) body.length), any(InputStream.class)))
                .thenReturn(sampleUpload(null));

        mockMvc.perform(post(FILES + "/stream").param("filename", "backup.txt")
                        .contentType(MediaType.APPLICATION_OCTET_STREAM).content(body)
                        .header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.LOCATION, "/api/v1/files/" + fileId))
                .andExpect(jsonPath("$.duplicate").value(false));

        verify(fileService).uploadStream(eq(userId), eq("backup.txt"), eq((long) body.length), any(InputStream.class));
    }

    @Test
    void aStreamedUploadNeedsAFilename() throws Exception {
        mockMvc.perform(post(FILES + "/stream").contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .content(new byte[] {1, 2, 3}).header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));

        verifyNoInteractions(fileService);
    }

    @Test
    void aStreamedUploadWithoutATokenIsRejected() throws Exception {
        mockMvc.perform(post(FILES + "/stream").param("filename", "a.txt")
                        .contentType(MediaType.APPLICATION_OCTET_STREAM).content(new byte[] {1}))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(fileService);
    }

    @Test
    void aStreamedUploadMustNotBeSentAsJson() throws Exception {
        mockMvc.perform(post(FILES + "/stream").param("filename", "a.txt")
                        .contentType(MediaType.APPLICATION_JSON).content("{}")
                        .header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isUnsupportedMediaType());

        verifyNoInteractions(fileService);
    }

    // ================= the safety net =================

    @Test
    void anUnexpectedFailureIsAGeneric500ThatLeaksNothing() throws Exception {
        when(fileService.getMetadata(userId, fileId)).thenThrow(new IllegalStateException("db password is hunter2"));

        String body = mockMvc.perform(get(FILES + "/" + fileId).header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error.code").value("INTERNAL_ERROR"))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("hunter2");
    }

    @Test
    void anUnsupportedHttpMethodIs405InTheStandardFormatWithAnAllowHeader() throws Exception {
        mockMvc.perform(put(FILES + "/" + fileId).header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.error.code").value("METHOD_NOT_ALLOWED"))
                .andExpect(header().exists(HttpHeaders.ALLOW));
    }

    @Test
    void anUnknownUrlWithAValidTokenIs404InTheStandardFormat() throws Exception {
        mockMvc.perform(get("/api/v1/does-not-exist").header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
    }

    @Test
    void theApiDocumentationPathsAreNotBehindAuthentication() throws Exception {
        // Springdoc is not part of this slice, so the path itself does not exist (404). The point of this
        // test is that the SECURITY rules let the request through instead of answering 401.
        mockMvc.perform(get("/v3/api-docs")).andExpect(status().isNotFound());
        mockMvc.perform(get("/swagger-ui/index.html")).andExpect(status().isNotFound());
    }
}
