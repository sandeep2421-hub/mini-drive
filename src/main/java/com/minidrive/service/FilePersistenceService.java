package com.minidrive.service;

import com.minidrive.entity.FileMetadata;
import com.minidrive.repository.FileMetadataRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Handles transactional database persistence separately from disk I/O so that
 * HikariCP database connections are not held open while streaming large files to disk,
 * and Spring AOP proxying applies cleanly without self-invocation.
 */
@Service
@RequiredArgsConstructor
public class FilePersistenceService {

    private final FileMetadataRepository fileMetadataRepository;

    @Transactional(rollbackFor = Exception.class)
    public FileMetadata saveFileWithChunks(FileMetadata metadata) {
        return fileMetadataRepository.saveAndFlush(metadata);
    }

    @Transactional(rollbackFor = Exception.class)
    public void deleteFileById(Long fileId) {
        fileMetadataRepository.deleteById(fileId);
        fileMetadataRepository.flush();
    }
}
