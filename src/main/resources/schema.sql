-- Mini-Drive Database Schema (MySQL 8+)
-- Separates logical file metadata from physical chunk storage locations.

CREATE TABLE IF NOT EXISTS file_metadata (
    id           BIGINT       NOT NULL AUTO_INCREMENT,
    file_name    VARCHAR(255) NOT NULL,
    content_type VARCHAR(150) NOT NULL,
    total_size   BIGINT       NOT NULL,
    sha256_hash  CHAR(64)     NOT NULL,
    created_at   DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),

    PRIMARY KEY (id),
    UNIQUE KEY uk_file_metadata_sha256 (sha256_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS file_chunks (
    id           BIGINT       NOT NULL AUTO_INCREMENT,
    file_id      BIGINT       NOT NULL,
    chunk_number INT          NOT NULL,
    chunk_hash   CHAR(64)     NOT NULL,
    chunk_path   VARCHAR(512) NOT NULL,

    PRIMARY KEY (id),
    CONSTRAINT fk_file_chunks_file_id
        FOREIGN KEY (file_id) REFERENCES file_metadata (id)
        ON DELETE CASCADE,
    UNIQUE KEY uk_file_chunks_file_order (file_id, chunk_number),
    INDEX idx_file_chunks_hash (chunk_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
