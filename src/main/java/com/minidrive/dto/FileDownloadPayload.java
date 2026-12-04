package com.minidrive.dto;

import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

public record FileDownloadPayload(
    String fileName,
    String contentType,
    long totalSize,
    StreamingResponseBody stream
) {}
