package com.cloudsync.dto;

import java.util.List;

/**
 * Files of ONE user that have identical content.
 *
 * @param wastedBytes the space taken by all copies except one
 */
public record DuplicateGroup(String sha256, long sizeBytes, int fileCount, long wastedBytes, List<FileResponse> files) {
}
