package com.minidrive.controller;

import com.minidrive.dto.FileDownloadPayload;
import com.minidrive.dto.FileSummaryResponse;
import com.minidrive.dto.FileUploadResponse;
import com.minidrive.exception.DuplicateFileException;
import com.minidrive.exception.GlobalExceptionHandler;
import com.minidrive.exception.ResourceNotFoundException;
import com.minidrive.service.FileService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(FileController.class)
@Import(GlobalExceptionHandler.class)
class FileControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private FileService fileService;

    @Test
    void upload_validFile_returns201Created() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", "notes.txt", MediaType.TEXT_PLAIN_VALUE, "hello mini-drive".getBytes(StandardCharsets.UTF_8));

        FileUploadResponse response = new FileUploadResponse(
                1L, "notes.txt", MediaType.TEXT_PLAIN_VALUE, 16L, "a".repeat(64), 1,
                LocalDateTime.now(), "File uploaded and chunked successfully.");

        when(fileService.uploadFile(any())).thenReturn(response);

        mockMvc.perform(multipart("/api/files/upload").file(file))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.fileId").value(1))
                .andExpect(jsonPath("$.fileName").value("notes.txt"))
                .andExpect(jsonPath("$.chunkCount").value(1));
    }

    @Test
    void upload_duplicateFile_returns409Conflict() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", "notes.txt", MediaType.TEXT_PLAIN_VALUE, "hello mini-drive".getBytes(StandardCharsets.UTF_8));

        when(fileService.uploadFile(any()))
                .thenThrow(new DuplicateFileException("File already exists (Deduplicated)", "a".repeat(64)));

        mockMvc.perform(multipart("/api/files/upload").file(file))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.message").value("File already exists (Deduplicated)"));
    }

    @Test
    void download_existingFile_streamsBytesWithHeaders() throws Exception {
        byte[] payloadBytes = "reassembled-binary-content".getBytes(StandardCharsets.UTF_8);
        FileDownloadPayload payload = new FileDownloadPayload(
                "notes.txt",
                MediaType.TEXT_PLAIN_VALUE,
                payloadBytes.length,
                outputStream -> {
                    outputStream.write(payloadBytes);
                    outputStream.flush();
                }
        );

        when(fileService.downloadFile(1L)).thenReturn(payload);

        MvcResult mvcResult = mockMvc.perform(get("/api/files/download/1"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(mvcResult))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, MediaType.TEXT_PLAIN_VALUE))
                .andExpect(header().string(HttpHeaders.CONTENT_LENGTH, String.valueOf(payloadBytes.length)))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"=?UTF-8?Q?notes.txt?=\"; filename*=UTF-8''notes.txt"))
                .andExpect(content().bytes(payloadBytes));
    }

    @Test
    void download_missingFile_returns404NotFound() throws Exception {
        when(fileService.downloadFile(999L))
                .thenThrow(new ResourceNotFoundException("File not found with id: 999"));

        mockMvc.perform(get("/api/files/download/999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.message").value("File not found with id: 999"));
    }

    @Test
    void listFiles_returns200JsonArray() throws Exception {
        when(fileService.listFiles()).thenReturn(List.of(
                new FileSummaryResponse(1L, "demo.pdf", "application/pdf", 5000L, "b".repeat(64), 1, LocalDateTime.now())
        ));

        mockMvc.perform(get("/api/files"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].fileId").value(1))
                .andExpect(jsonPath("$[0].fileName").value("demo.pdf"))
                .andExpect(jsonPath("$[0].chunkCount").value(1));
    }

    @Test
    void deleteFile_existingFile_returns204NoContent() throws Exception {
        doNothing().when(fileService).deleteFile(1L);

        mockMvc.perform(delete("/api/files/1"))
                .andExpect(status().isNoContent());
    }

    @Test
    void deleteFile_missingFile_returns404NotFound() throws Exception {
        doThrow(new ResourceNotFoundException("File not found with id: 999"))
                .when(fileService).deleteFile(999L);

        mockMvc.perform(delete("/api/files/999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }
}
