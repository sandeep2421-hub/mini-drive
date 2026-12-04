package com.minidrive.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

/**
 * Represents an individual fixed-size chunk belonging to a {@link FileMetadata} record.
 */
@Entity
@Table(
    name = "file_chunks",
    uniqueConstraints = {
        @UniqueConstraint(name = "uk_file_chunks_file_order", columnNames = {"file_id", "chunk_number"})
    },
    indexes = {
        @Index(name = "idx_file_chunks_hash", columnList = "chunk_hash")
    }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@ToString
public class FileChunk {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ToString.Exclude
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(
        name = "file_id",
        nullable = false,
        foreignKey = @ForeignKey(name = "fk_file_chunks_file_id")
    )
    private FileMetadata fileMetadata;

    @Column(name = "chunk_number", nullable = false)
    private Integer chunkNumber;

    @Column(name = "chunk_hash", nullable = false, length = 64, columnDefinition = "CHAR(64)")
    private String chunkHash;

    @Column(name = "chunk_path", nullable = false, length = 512)
    private String chunkPath;
}
