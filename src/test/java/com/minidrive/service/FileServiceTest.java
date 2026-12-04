package com.minidrive.service;

import com.minidrive.dto.FileDownloadPayload;
import com.minidrive.dto.FileSummaryResponse;
import com.minidrive.dto.FileUploadResponse;
import com.minidrive.entity.FileChunk;
import com.minidrive.entity.FileMetadata;
import com.minidrive.exception.DuplicateFileException;
import com.minidrive.exception.FileStorageException;
import com.minidrive.exception.ResourceNotFoundException;
import com.minidrive.repository.FileChunkRepository;
import com.minidrive.repository.FileMetadataRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FileServiceTest {

    private static final int FIVE_MB = 5 * 1024 * 1024;

    @TempDir
    Path tempDir;

    @Mock
    private FileMetadataRepository fileMetadataRepository;

    @Mock
    private FileChunkRepository fileChunkRepository;

    @Mock
    private FilePersistenceService filePersistenceService;

    private FileService fileService;

    @BeforeEach
    void setUp() {
        fileService = new FileService(
                fileMetadataRepository,
                fileChunkRepository,
                filePersistenceService,
                tempDir.toString()
        );
    }

    @Test
    void uploadFile_multiChunk_splitsInto5MbChunksAndPersistsMetadata() throws Exception {
        byte[] content = randomBytes(FIVE_MB + FIVE_MB + 1024); // 10 MB + 1 KB -> 3 chunks
        MockMultipartFile multipartFile = new MockMultipartFile(
                "file", "backup.tar", "application/x-tar", content);

        when(fileMetadataRepository.existsBySha256Hash(anyString())).thenReturn(false);
        when(filePersistenceService.saveFileWithChunks(any(FileMetadata.class)))
                .thenAnswer(invocation -> {
                    FileMetadata metadata = invocation.getArgument(0);
                    metadata.setId(1L);
                    metadata.setCreatedAt(LocalDateTime.now());
                    return metadata;
                });

        FileUploadResponse response = fileService.uploadFile(multipartFile);

        assertEquals(1L, response.fileId());
        assertEquals("backup.tar", response.fileName());
        assertEquals(content.length, response.totalSize());
        assertEquals(3, response.chunkCount());
        assertEquals(sha256Hex(content), response.sha256Hash());

        List<Path> storedChunks = listRegularFiles(tempDir);
        assertEquals(3, storedChunks.size());
        long totalDiskBytes = storedChunks.stream().mapToLong(p -> p.toFile().length()).sum();
        assertEquals(content.length, totalDiskBytes);
    }

    @Test
    void uploadFile_exactMultipleOf5Mb_doesNotCreateEmptyTrailingChunk() {
        byte[] content = randomBytes(FIVE_MB * 2); // Exact 10 MB -> 2 chunks
        MockMultipartFile multipartFile = new MockMultipartFile(
                "file", "exact.bin", "application/octet-stream", content);

        when(fileMetadataRepository.existsBySha256Hash(anyString())).thenReturn(false);
        when(filePersistenceService.saveFileWithChunks(any(FileMetadata.class)))
                .thenAnswer(invocation -> {
                    FileMetadata metadata = invocation.getArgument(0);
                    metadata.setId(2L);
                    metadata.setCreatedAt(LocalDateTime.now());
                    return metadata;
                });

        FileUploadResponse response = fileService.uploadFile(multipartFile);

        assertEquals(2, response.chunkCount());
        assertEquals(2, listRegularFiles(tempDir).size());
    }

    @Test
    void uploadFile_duplicateHash_throwsDuplicateFileExceptionWithoutWritingChunks() {
        byte[] content = randomBytes(4096);
        MockMultipartFile multipartFile = new MockMultipartFile(
                "file", "dup.txt", "text/plain", content);

        when(fileMetadataRepository.existsBySha256Hash(anyString())).thenReturn(true);

        DuplicateFileException ex = assertThrows(
                DuplicateFileException.class,
                () -> fileService.uploadFile(multipartFile)
        );

        assertEquals("File already exists (Deduplicated)", ex.getMessage());
        verify(filePersistenceService, never()).saveFileWithChunks(any());
        assertTrue(listRegularFiles(tempDir).isEmpty());
    }

    @Test
    void uploadFile_databaseFailure_deletesWrittenChunksFromDisk() {
        byte[] content = randomBytes(FIVE_MB + 512); // 2 chunks
        MockMultipartFile multipartFile = new MockMultipartFile(
                "file", "fail-db.bin", "application/octet-stream", content);

        when(fileMetadataRepository.existsBySha256Hash(anyString())).thenReturn(false);
        when(filePersistenceService.saveFileWithChunks(any()))
                .thenThrow(new RuntimeException("Simulated MySQL failure"));

        assertThrows(FileStorageException.class, () -> fileService.uploadFile(multipartFile));
        assertTrue(listAllEntries(tempDir).isEmpty(), "All chunks and temp upload folder must be cleaned up");
    }

    @Test
    void uploadFile_concurrentDuplicateRace_cleansDiskAndThrowsDuplicateFileException() {
        byte[] content = randomBytes(2048);
        MockMultipartFile multipartFile = new MockMultipartFile(
                "file", "race.bin", "application/octet-stream", content);

        when(fileMetadataRepository.existsBySha256Hash(anyString()))
                .thenReturn(false)
                .thenReturn(true);
        when(filePersistenceService.saveFileWithChunks(any()))
                .thenThrow(new DataIntegrityViolationException("Duplicate entry for uk_file_metadata_sha256"));

        assertThrows(DuplicateFileException.class, () -> fileService.uploadFile(multipartFile));
        assertTrue(listAllEntries(tempDir).isEmpty());
    }

    @Test
    void downloadFile_reassemblesChunksInOrderAndMatchesOriginalBytes() throws Exception {
        byte[] original = randomBytes(6000);
        byte[] part0 = Arrays.copyOfRange(original, 0, 4000);
        byte[] part1 = Arrays.copyOfRange(original, 4000, 6000);

        Path chunk0Path = tempDir.resolve("chunk_0.bin");
        Path chunk1Path = tempDir.resolve("chunk_1.bin");
        Files.write(chunk0Path, part0);
        Files.write(chunk1Path, part1);

        FileMetadata metadata = FileMetadata.builder()
                .id(10L)
                .fileName("report.pdf")
                .contentType("application/pdf")
                .totalSize((long) original.length)
                .sha256Hash(sha256Hex(original))
                .build();

        List<FileChunk> chunks = List.of(
                FileChunk.builder().chunkNumber(0).chunkHash("h0").chunkPath(chunk0Path.toString()).build(),
                FileChunk.builder().chunkNumber(1).chunkHash("h1").chunkPath(chunk1Path.toString()).build()
        );

        when(fileMetadataRepository.findById(10L)).thenReturn(Optional.of(metadata));
        when(fileChunkRepository.findByFileMetadataIdOrderByChunkNumberAsc(10L)).thenReturn(chunks);

        FileDownloadPayload payload = fileService.downloadFile(10L);

        assertEquals("report.pdf", payload.fileName());
        assertEquals("application/pdf", payload.contentType());
        assertEquals(original.length, payload.totalSize());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        payload.stream().writeTo(out);
        assertArrayEquals(original, out.toByteArray());
    }

    @Test
    void downloadFile_missingFileId_throwsResourceNotFoundException() {
        when(fileMetadataRepository.findById(999L)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> fileService.downloadFile(999L));
    }

    @Test
    void downloadFile_missingChunkOnDisk_throwsFileStorageExceptionBeforeStreaming() {
        FileMetadata metadata = FileMetadata.builder()
                .id(11L)
                .fileName("broken.bin")
                .contentType("application/octet-stream")
                .totalSize(100L)
                .sha256Hash("a".repeat(64))
                .build();

        List<FileChunk> chunks = List.of(
                FileChunk.builder()
                        .chunkNumber(0)
                        .chunkHash("b".repeat(64))
                        .chunkPath(tempDir.resolve("does_not_exist.bin").toString())
                        .build()
        );

        when(fileMetadataRepository.findById(11L)).thenReturn(Optional.of(metadata));
        when(fileChunkRepository.findByFileMetadataIdOrderByChunkNumberAsc(11L)).thenReturn(chunks);

        assertThrows(FileStorageException.class, () -> fileService.downloadFile(11L));
    }

    @Test
    void listFiles_delegatesToSummaryProjectionQuery() {
        List<FileSummaryResponse> expected = List.of(
                new FileSummaryResponse(1L, "a.bin", "application/octet-stream", 1024L, "a".repeat(64), 1, LocalDateTime.now())
        );
        when(fileMetadataRepository.findAllSummariesOrderByCreatedAtDesc()).thenReturn(expected);

        assertEquals(expected, fileService.listFiles());
    }

    @Test
    void deleteFile_existingFile_deletesDbRecordAndChunkFilesFromDisk() throws Exception {
        Path uploadDir = Files.createDirectory(tempDir.resolve("batch-1"));
        Path chunk0 = uploadDir.resolve("chunk_0.bin");
        Files.writeString(chunk0, "chunk-data");

        when(fileMetadataRepository.existsById(5L)).thenReturn(true);
        when(fileChunkRepository.findByFileMetadataIdOrderByChunkNumberAsc(5L))
                .thenReturn(List.of(FileChunk.builder().chunkNumber(0).chunkHash("h").chunkPath(chunk0.toString()).build()));

        fileService.deleteFile(5L);

        verify(filePersistenceService).deleteFileById(5L);
        assertTrue(listAllEntries(tempDir).isEmpty(), "Chunk file and upload folder should be deleted");
    }

    @Test
    void deleteFile_missingFileId_throwsResourceNotFoundException() {
        when(fileMetadataRepository.existsById(404L)).thenReturn(false);

        assertThrows(ResourceNotFoundException.class, () -> fileService.deleteFile(404L));
        verify(filePersistenceService, never()).deleteFileById(any());
    }

    private byte[] randomBytes(int size) {
        byte[] bytes = new byte[size];
        new Random(12345L).nextBytes(bytes);
        return bytes;
    }

    private String sha256Hex(byte[] data) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
        return HexFormat.of().formatHex(digest);
    }

    private List<Path> listRegularFiles(Path root) {
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(Files::isRegularFile).toList();
        } catch (IOException ex) {
            throw new RuntimeException(ex);
        }
    }

    private List<Path> listAllEntries(Path root) {
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(p -> !p.equals(root)).toList();
        } catch (IOException ex) {
            throw new RuntimeException(ex);
        }
    }
}
