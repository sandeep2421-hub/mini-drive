package com.minidrive.repository;

import com.minidrive.entity.FileChunk;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface FileChunkRepository extends JpaRepository<FileChunk, Long> {

    List<FileChunk> findByFileMetadataIdOrderByChunkNumberAsc(Long fileId);
}
