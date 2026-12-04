package com.minidrive.repository;

import com.minidrive.dto.FileSummaryResponse;
import com.minidrive.entity.FileMetadata;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface FileMetadataRepository extends JpaRepository<FileMetadata, Long> {

    Optional<FileMetadata> findBySha256Hash(String sha256Hash);

    boolean existsBySha256Hash(String sha256Hash);

    @Query("""
            SELECT new com.minidrive.dto.FileSummaryResponse(
                f.id, f.fileName, f.contentType, f.totalSize, f.sha256Hash, SIZE(f.chunks), f.createdAt
            )
            FROM FileMetadata f
            ORDER BY f.createdAt DESC
            """)
    List<FileSummaryResponse> findAllSummariesOrderByCreatedAtDesc();
}
