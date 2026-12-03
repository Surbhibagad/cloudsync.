package com.cloudsync.controller;

import com.cloudsync.dto.DuplicateGroup;
import com.cloudsync.dto.ErrorResponse;
import com.cloudsync.dto.FileResponse;
import com.cloudsync.dto.FileSearchRequest;
import com.cloudsync.dto.PageResponse;
import com.cloudsync.dto.UploadResponse;
import com.cloudsync.exception.InvalidRequestException;
import com.cloudsync.exception.StorageException;
import com.cloudsync.security.CurrentUser;
import com.cloudsync.service.FileDownload;
import com.cloudsync.service.FileService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * HTTP layer of file management. Each method does three things only: read the request, call
 * {@link FileService}, shape the response. All rules (ownership, size, type, cleanup) are in the service.
 *
 * <p>WHO is calling always comes from the verified token ({@link CurrentUser}). None of these
 * endpoints accepts a user id from the client.
 */
@RestController
@RequestMapping("/api/v1/files")
@Tag(name = "Files", description = "Upload, download, list, search and delete the caller's own files")
@SecurityRequirement(name = "bearerAuth")
@ApiResponses({
        @ApiResponse(responseCode = "401", description = "Missing, invalid or expired token",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
})
public class FileController {

    private static final Logger log = LoggerFactory.getLogger(FileController.class);

    private final FileService fileService;

    public FileController(FileService fileService) {
        this.fileService = fileService;
    }

    @Operation(summary = "Upload a file",
            description = "multipart/form-data with one part named 'file'. The size limit and the allowed "
                    + "file types are checked by the server. The stored content type is decided by the server, "
                    + "not taken from the request. The response says whether you already have a file with "
                    + "identical content (duplicate / duplicateOf). Duplicates are allowed. Limit for this "
                    + "endpoint: 100 MB. Use POST /files/stream for larger files.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Stored. The Location header points to the new file"),
            @ApiResponse(responseCode = "422", description = "The file does not fit in the user's storage quota",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "400", description = "No file, empty file or invalid file name",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "413", description = "File larger than the maximum",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "415", description = "File type not allowed, or content does not match the extension",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "503", description = "Object storage unavailable. Nothing was kept",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<UploadResponse> upload(@RequestPart("file") MultipartFile file,
                                                 @Parameter(hidden = true) Authentication authentication) {
        UploadResponse created = fileService.upload(CurrentUser.id(authentication), file);
        return ResponseEntity.created(URI.create("/api/v1/files/" + created.id())).body(created);
    }

    @Operation(summary = "Upload a large file as a raw stream",
            description = "The request body IS the file (Content-Type application/octet-stream) and the name goes in "
                    + "the 'filename' query parameter. The body is streamed straight to storage, which uploads it "
                    + "as an S3 multipart upload. Nothing is buffered in memory or on disk. A Content-Length header is "
                    + "required (chunked transfer encoding is not supported). Limit: 1 GB by default. All other "
                    + "rules (type allowlist, quota, duplicates, cleanup after failures) are the same as for POST /files.")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(
            mediaType = "application/octet-stream", schema = @Schema(type = "string", format = "binary")))
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Stored. The Location header points to the new file"),
            @ApiResponse(responseCode = "400", description = "Missing filename, empty body, or no Content-Length",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "413", description = "File larger than the stream limit",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "415", description = "File type not allowed, or content does not match the extension",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "422", description = "The file does not fit in the user's storage quota",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "503", description = "Object storage unavailable. Nothing was kept",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    @PostMapping(path = "/stream", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public ResponseEntity<UploadResponse> uploadStream(
            @Parameter(description = "Name of the file, for example backup.zip", required = true)
            @RequestParam("filename") String filename,
            HttpServletRequest request,
            @Parameter(hidden = true) Authentication authentication) throws IOException {
        long length = request.getContentLengthLong();
        if (length < 0) {
            throw new InvalidRequestException("A Content-Length header is required (chunked transfer is not supported)");
        }
        UploadResponse created = fileService.uploadStream(
                CurrentUser.id(authentication), filename, length, request.getInputStream());
        return ResponseEntity.created(URI.create("/api/v1/files/" + created.id())).body(created);
    }

    @Operation(summary = "List groups of duplicate files",
            description = "Groups of YOUR files with identical content (same SHA-256), most repeated first, at most 100 groups. "
                    + "Only your own files are compared. Each group reports the space wasted by the extra copies.")
    @GetMapping("/duplicates")
    public List<DuplicateGroup> duplicates(@Parameter(hidden = true) Authentication authentication) {
        return fileService.listDuplicates(CurrentUser.id(authentication));
    }

    @Operation(summary = "List and search the caller's files",
            description = "Only the caller's own files are returned. All filters are optional and combine with AND.")
    @ApiResponse(responseCode = "400", description = "A parameter is invalid (for example size=1000 or an unknown sort field)",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @GetMapping
    public PageResponse<FileResponse> list(
            @Parameter(description = "File name contains this text (case-insensitive)")
            @RequestParam(name = "q", required = false) String q,
            @Parameter(description = "Exact content type, for example application/pdf, or a family such as image/*")
            @RequestParam(name = "contentType", required = false) String contentType,
            @Parameter(description = "Smallest size in bytes")
            @RequestParam(name = "minSize", required = false) Long minSize,
            @Parameter(description = "Largest size in bytes")
            @RequestParam(name = "maxSize", required = false) Long maxSize,
            @Parameter(description = "Uploaded at or after this instant, ISO-8601 in UTC, for example 2026-12-01T00:00:00Z")
            @RequestParam(name = "from", required = false) Instant from,
            @Parameter(description = "Uploaded at or before this instant, ISO-8601 in UTC")
            @RequestParam(name = "to", required = false) Instant to,
            @Parameter(description = "Zero-based page number", example = "0")
            @RequestParam(name = "page", required = false) Integer page,
            @Parameter(description = "Page size, 1 to 100", example = "20")
            @RequestParam(name = "size", required = false) Integer size,
            @Parameter(description = "field,direction. Fields: uploadedAt, originalFilename, sizeBytes, contentType", example = "uploadedAt,desc")
            @RequestParam(name = "sort", required = false) String sort,
            @Parameter(hidden = true) Authentication authentication) {
        return fileService.list(CurrentUser.id(authentication),
                new FileSearchRequest(q, contentType, minSize, maxSize, from, to, page, size, sort));
    }

    @Operation(summary = "Get a file's metadata")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The file's metadata"),
            @ApiResponse(responseCode = "404", description = "No such file, or it belongs to someone else",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    @GetMapping("/{id}")
    public FileResponse metadata(@PathVariable("id") UUID id,
                                 @Parameter(hidden = true) Authentication authentication) {
        return fileService.getMetadata(CurrentUser.id(authentication), id);
    }

    @Operation(summary = "Download a file",
            description = "Streams the content as an attachment. Ownership is checked before storage is touched.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The file content",
                    content = @Content(mediaType = "application/octet-stream",
                            schema = @Schema(type = "string", format = "binary"))),
            @ApiResponse(responseCode = "404", description = "No such file, or it belongs to someone else",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "503", description = "Object storage unavailable",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    @GetMapping("/{id}/download")
    public void download(@PathVariable("id") UUID id,
                         @Parameter(hidden = true) Authentication authentication,
                         @Parameter(hidden = true) HttpServletResponse response) {
        // The service verifies ownership first. If that fails, nothing has been written to the response yet.
        FileDownload download = fileService.download(CurrentUser.id(authentication), id);

        // The response is written by hand (not returned as a Resource) so the bytes are copied straight
        // from storage to the client in small chunks, and so HTTP Range handling cannot try to read the
        // one-shot stream twice.
        try (InputStream content = download.content()) {
            response.setContentType(download.contentType());
            response.setContentLengthLong(download.sizeBytes());
            // "attachment" makes the browser save the file instead of displaying it.
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                    .filename(download.filename(), StandardCharsets.UTF_8).build().toString());
            response.setHeader("X-Content-Type-Options", "nosniff");
            content.transferTo(response.getOutputStream());
        } catch (IOException e) {
            if (!response.isCommitted()) {
                response.reset();   // drop the headers set above so a clean JSON error can be written
                throw new StorageException("The file could not be read from storage", e);
            }
            // Bytes were already sent: the client most likely disconnected. Nothing more can be sent.
            log.warn("Download of file {} was interrupted", id);
        }
    }

    @Operation(summary = "Delete a file",
            description = "The file disappears immediately. Removal from storage is finished in the "
                    + "background if storage is temporarily unavailable.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "Deleted"),
            @ApiResponse(responseCode = "404", description = "No such file, or it belongs to someone else",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable("id") UUID id,
                                       @Parameter(hidden = true) Authentication authentication) {
        fileService.delete(CurrentUser.id(authentication), id);
        return ResponseEntity.noContent().build();
    }
}
