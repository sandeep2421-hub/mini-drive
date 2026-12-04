package com.minidrive.dto;

import java.time.LocalDateTime;

public record FileSummaryResponse(
    Long fileId,
    String fileName,
    String contentType,
    long totalSize,
    String sha256Hash,
    int chunkCount,
    LocalDateTime createdAt
) {}
