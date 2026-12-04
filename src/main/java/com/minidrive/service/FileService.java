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
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Slf4j
@Service
public class FileService {

    private static final int CHUNK_SIZE_BYTES = 5 * 1024 * 1024; // 5 MB
    private static final int STREAM_BUFFER_SIZE = 8192; // 8 KB streaming buffer
    private static final HexFormat HEX_FORMAT = HexFormat.of();

    private final FileMetadataRepository fileMetadataRepository;
    private final FileChunkRepository fileChunkRepository;
    private final FilePersistenceService filePersistenceService;
    private final Path storageRoot;

    public FileService(
            FileMetadataRepository fileMetadataRepository,
            FileChunkRepository fileChunkRepository,
            FilePersistenceService filePersistenceService,
            @Value("${minidrive.storage.chunk-dir}") String chunkDir) {
        this.fileMetadataRepository = fileMetadataRepository;
        this.fileChunkRepository = fileChunkRepository;
        this.filePersistenceService = filePersistenceService;
        this.storageRoot = Path.of(chunkDir).toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.storageRoot);
        } catch (IOException ex) {
            throw new FileStorageException("Could not initialize chunk storage directory: " + this.storageRoot, ex);
        }
    }

    public FileUploadResponse uploadFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Uploaded file must not be null or empty.");
        }

        // 1. Compute whole-file SHA-256 using streaming DigestInputStream (constant memory)
        String fileHash = calculateSha256(file);

        // 2. Deduplication check before writing any chunks to disk
        if (fileMetadataRepository.existsBySha256Hash(fileHash)) {
            throw new DuplicateFileException("File already exists (Deduplicated)", fileHash);
        }

        String safeFileName = sanitizeFileName(file.getOriginalFilename());
        String contentType = normalizeContentType(file.getContentType());

        Path uploadDir = storageRoot.resolve(UUID.randomUUID().toString());
        List<Path> writtenChunkPaths = new ArrayList<>();

        try {
            Files.createDirectories(uploadDir);

            FileMetadata metadata = FileMetadata.builder()
                    .fileName(safeFileName)
                    .contentType(contentType)
                    .totalSize(file.getSize())
                    .sha256Hash(fileHash)
                    .build();

            // 3. Split file stream into 5MB chunks, hash each chunk, and write to disk
            splitAndWriteChunks(file, uploadDir, metadata, writtenChunkPaths);

            // 4. Persist metadata + chunks inside a @Transactional DB block
            FileMetadata saved = filePersistenceService.saveFileWithChunks(metadata);

            return new FileUploadResponse(
                    saved.getId(),
                    saved.getFileName(),
                    saved.getContentType(),
                    saved.getTotalSize(),
                    saved.getSha256Hash(),
                    saved.getChunks().size(),
                    saved.getCreatedAt(),
                    "File uploaded and chunked successfully."
            );
        } catch (DuplicateFileException ex) {
            cleanupWrittenChunks(writtenChunkPaths, uploadDir);
            throw ex;
        } catch (DataIntegrityViolationException ex) {
            cleanupWrittenChunks(writtenChunkPaths, uploadDir);
            // Handle concurrent upload race condition hitting uk_file_metadata_sha256
            if (fileMetadataRepository.existsBySha256Hash(fileHash)) {
                throw new DuplicateFileException("File already exists (Deduplicated)", fileHash);
            }
            throw new FileStorageException("Database error while saving file metadata and chunks.", ex);
        } catch (Exception ex) {
            cleanupWrittenChunks(writtenChunkPaths, uploadDir);
            throw new FileStorageException("Failed to upload and chunk file: " + safeFileName, ex);
        }
    }

    public FileDownloadPayload downloadFile(Long fileId) {
        FileMetadata metadata = fileMetadataRepository.findById(fileId)
                .orElseThrow(() -> new ResourceNotFoundException("File not found with id: " + fileId));

        List<FileChunk> orderedChunks = fileChunkRepository.findByFileMetadataIdOrderByChunkNumberAsc(fileId);
        if (orderedChunks.isEmpty()) {
            throw new FileStorageException("No chunks found for file id: " + fileId);
        }

        // Verify all chunk paths exist on disk before committing 200 OK response headers
        List<Path> chunkPaths = new ArrayList<>(orderedChunks.size());
        for (FileChunk chunk : orderedChunks) {
            Path path = Path.of(chunk.getChunkPath());
            if (!Files.exists(path) || !Files.isReadable(path)) {
                throw new FileStorageException(
                        "Missing or unreadable chunk #" + chunk.getChunkNumber() + " for file id: " + fileId);
            }
            chunkPaths.add(path);
        }

        StreamingResponseBody streamingBody = outputStream -> {
            byte[] buffer = new byte[STREAM_BUFFER_SIZE]; // Constant 8 KB memory footprint per stream
            for (Path chunkPath : chunkPaths) {
                try (InputStream chunkIn = Files.newInputStream(chunkPath)) {
                    int bytesRead;
                    while ((bytesRead = chunkIn.read(buffer)) != -1) {
                        outputStream.write(buffer, 0, bytesRead);
                    }
                }
            }
            outputStream.flush();
        };

        return new FileDownloadPayload(
                metadata.getFileName(),
                metadata.getContentType(),
                metadata.getTotalSize(),
                streamingBody
        );
    }

    public List<FileSummaryResponse> listFiles() {
        return fileMetadataRepository.findAllSummariesOrderByCreatedAtDesc();
    }

    public void deleteFile(Long fileId) {
        if (!fileMetadataRepository.existsById(fileId)) {
            throw new ResourceNotFoundException("File not found with id: " + fileId);
        }

        List<FileChunk> chunks = fileChunkRepository.findByFileMetadataIdOrderByChunkNumberAsc(fileId);
        List<Path> chunkPaths = new ArrayList<>(chunks.size());
        Set<Path> parentDirs = new HashSet<>();

        for (FileChunk chunk : chunks) {
            Path path = Path.of(chunk.getChunkPath()).toAbsolutePath().normalize();
            chunkPaths.add(path);
            Path parent = path.getParent();
            if (parent != null && !parent.equals(storageRoot)) {
                parentDirs.add(parent);
            }
        }

        // Delete DB metadata & chunk rows first so metadata never points to deleted disk chunks
        filePersistenceService.deleteFileById(fileId);

        for (Path chunkPath : chunkPaths) {
            try {
                Files.deleteIfExists(chunkPath);
            } catch (IOException ex) {
                log.warn("Failed to delete chunk file after DB deletion: {}", chunkPath, ex);
            }
        }
        for (Path parentDir : parentDirs) {
            try {
                Files.deleteIfExists(parentDir);
            } catch (IOException ex) {
                log.debug("Did not remove directory after chunk cleanup: {}", parentDir, ex);
            }
        }
    }

    private String calculateSha256(MultipartFile file) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[STREAM_BUFFER_SIZE];
            try (InputStream rawStream = file.getInputStream();
                 DigestInputStream digestStream = new DigestInputStream(rawStream, digest)) {
                while (digestStream.read(buffer) != -1) {
                    // DigestInputStream updates MessageDigest automatically as bytes flow through
                }
            }
            return HEX_FORMAT.formatHex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException ex) {
            throw new FileStorageException("Failed to calculate SHA-256 hash for uploaded file.", ex);
        }
    }

    private void splitAndWriteChunks(
            MultipartFile file,
            Path uploadDir,
            FileMetadata metadata,
            List<Path> writtenChunkPaths) throws IOException, NoSuchAlgorithmException {

        byte[] buffer = new byte[STREAM_BUFFER_SIZE];
        int chunkNumber = 0;

        try (InputStream inputStream = file.getInputStream()) {
            OutputStream chunkOut = null;
            MessageDigest chunkDigest = null;
            Path currentChunkPath = null;
            long bytesInCurrentChunk = 0;

            try {
                int bytesRead;
                while ((bytesRead = inputStream.read(buffer)) != -1) {
                    int offset = 0;
                    while (offset < bytesRead) {
                        if (chunkOut == null) {
                            currentChunkPath = uploadDir.resolve("chunk_" + chunkNumber + ".bin");
                            // Track path immediately so partial files are cleaned up on mid-chunk failure
                            writtenChunkPaths.add(currentChunkPath);
                            chunkOut = new BufferedOutputStream(Files.newOutputStream(currentChunkPath));
                            chunkDigest = MessageDigest.getInstance("SHA-256");
                            bytesInCurrentChunk = 0;
                        }

                        int bytesToWrite = (int) Math.min(CHUNK_SIZE_BYTES - bytesInCurrentChunk, bytesRead - offset);
                        chunkOut.write(buffer, offset, bytesToWrite);
                        chunkDigest.update(buffer, offset, bytesToWrite);

                        offset += bytesToWrite;
                        bytesInCurrentChunk += bytesToWrite;

                        if (bytesInCurrentChunk == CHUNK_SIZE_BYTES) {
                            chunkOut.close();
                            chunkOut = null;
                            attachChunk(metadata, chunkNumber, chunkDigest, currentChunkPath);
                            chunkNumber++;
                        }
                    }
                }

                // Close and record the final partial chunk (< 5 MB)
                if (chunkOut != null) {
                    chunkOut.close();
                    chunkOut = null;
                    attachChunk(metadata, chunkNumber, chunkDigest, currentChunkPath);
                }
            } finally {
                if (chunkOut != null) {
                    try {
                        chunkOut.close();
                    } catch (IOException closeEx) {
                        log.warn("Failed to close chunk output stream during cleanup: {}", currentChunkPath, closeEx);
                    }
                }
            }
        }
    }

    private void attachChunk(
            FileMetadata metadata,
            int chunkNumber,
            MessageDigest chunkDigest,
            Path chunkPath) {
        String chunkHash = HEX_FORMAT.formatHex(chunkDigest.digest());
        FileChunk chunk = FileChunk.builder()
                .chunkNumber(chunkNumber)
                .chunkHash(chunkHash)
                .chunkPath(chunkPath.toAbsolutePath().normalize().toString())
                .build();
        metadata.addChunk(chunk);
    }

    private void cleanupWrittenChunks(List<Path> writtenChunkPaths, Path uploadDir) {
        for (Path chunkPath : writtenChunkPaths) {
            try {
                Files.deleteIfExists(chunkPath);
            } catch (IOException ex) {
                log.error("Failed to delete orphaned chunk file during rollback cleanup: {}", chunkPath, ex);
            }
        }
        try {
            Files.deleteIfExists(uploadDir);
        } catch (IOException ex) {
            log.warn("Failed to remove temporary upload directory during cleanup: {}", uploadDir, ex);
        }
    }

    private String sanitizeFileName(String originalFilename) {
        if (originalFilename == null || originalFilename.isBlank()) {
            return "unnamed_file";
        }
        String baseName = Path.of(originalFilename).getFileName().toString().trim();
        if (baseName.isEmpty()) {
            return "unnamed_file";
        }
        return baseName.length() > 255 ? baseName.substring(0, 255) : baseName;
    }

    private String normalizeContentType(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return "application/octet-stream";
        }
        String trimmed = contentType.trim();
        return trimmed.length() > 150 ? trimmed.substring(0, 150) : trimmed;
    }
}
