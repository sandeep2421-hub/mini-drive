package com.minidrive.dto;

import java.time.LocalDateTime;

public record FileUploadResponse(
    Long fileId,
    String fileName,
    String contentType,
    Long totalSize,
    String sha256Hash,
    int chunkCount,
    LocalDateTime createdAt,
    String message
) {}
