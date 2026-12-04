# Mini-Drive — Distributed File Storage System

A backend file storage system inspired by Google Drive, built with **Java 17**, **Spring Boot 3**, **Spring Data JPA**, **MySQL**, and **Maven**. Implements fixed-size file chunking (5 MB), SHA-256 deduplication, constant-memory streaming reassembly, and a web UI served at `http://localhost:8080/`.

---

## Project Roadmap & Current Status

| Phase | Scope | Status |
| :--- | :--- | :--- |
| **Phase 1** | Maven Setup, MySQL Config, SQL Schema (`file_metadata`, `file_chunks`), JPA Entities | **Completed** |
| **Phase 2** | Repositories, `FileService` + `FilePersistenceService` (SHA-256 deduplication + 5 MB chunking), `FileController` (`POST /api/files/upload`), `@RestControllerAdvice` | **Completed** |
| **Phase 3** | `GET /api/files/download/{fileId}` (`StreamingResponseBody` 8 KB reassembly), `ResourceNotFoundException` (`404`), Interview Prep & Resume Bullets | **Completed** |
| **Web UI & Tests** | `src/main/resources/static/index.html`, `GET /api/files`, `DELETE /api/files/{fileId}`, `.gitignore`, 18 JUnit 5 + MockMvc tests | **Completed** |

> **AI Handoff Note:** All 3 core phases, the Web UI, and automated tests are complete. If extending this project further (see "Potential Next Extensions" below), update this `README.md` after every change.

---

## Tech Stack & Environment

- **Language:** Java 17
- **Framework:** Spring Boot `3.3.5` (`spring-boot-starter-web`, `spring-boot-starter-data-jpa`, `spring-boot-starter-test`)
- **Database:** MySQL 8+ (`com.mysql:mysql-connector-j`)
- **Build Tool:** Maven
- **Utilities:** Lombok (configured in `maven-compiler-plugin` `annotationProcessorPaths`)

---

## Completed Architecture & File Map

### Phase 1 — Setup, Schema & Entities
- `pom.xml` — Spring Boot `3.3.5`, Java `17`, Web, JPA, MySQL connector, Lombok, Test.
- `src/main/resources/application.properties` — MySQL connection (`mini_drive`), `spring.sql.init.mode=always`, `spring.jpa.hibernate.ddl-auto=validate`, `spring.jpa.open-in-view=false`, 200 MB multipart limits, `minidrive.storage.chunk-dir=./storage/chunks`.
- `src/main/resources/schema.sql` — `file_metadata` (unique `sha256_hash` `CHAR(64)`) and `file_chunks` (FK `file_id` with `ON DELETE CASCADE`, unique `(file_id, chunk_number)`, indexed `chunk_hash`).
- `src/main/java/com/minidrive/MiniDriveApplication.java` — Spring Boot entry point.
- `src/main/java/com/minidrive/entity/FileMetadata.java` & `FileChunk.java` — JPA entities with bidirectional mapping (`@OrderBy("chunkNumber ASC")`).

### Phase 2 — Repositories, Upload & Chunking API
- `src/main/java/com/minidrive/repository/FileMetadataRepository.java` — `findBySha256Hash(String)`, `existsBySha256Hash(String)`, `findAllSummariesOrderByCreatedAtDesc()`.
- `src/main/java/com/minidrive/repository/FileChunkRepository.java` — `findByFileMetadataIdOrderByChunkNumberAsc(Long fileId)`.
- `src/main/java/com/minidrive/dto/FileUploadResponse.java` & `ApiErrorResponse.java` — Java 17 `record` DTOs.
- `src/main/java/com/minidrive/exception/DuplicateFileException.java`, `FileStorageException.java`, `GlobalExceptionHandler.java`.
- `src/main/java/com/minidrive/service/FilePersistenceService.java` — `@Transactional(rollbackFor = Exception.class)` persistence boundary for `saveFileWithChunks` and `deleteFileById`.
- `src/main/java/com/minidrive/service/FileService.java` — streaming `DigestInputStream` SHA-256 check, 5 MB chunking with 8 KB buffer, per-chunk SHA-256 hashing, and rollback disk cleanup.
- `src/main/java/com/minidrive/controller/FileController.java` — `POST /api/files/upload`.

### Phase 3 — Download & Streaming Reassembly API
- `src/main/java/com/minidrive/exception/ResourceNotFoundException.java` — thrown when `fileId` is absent; mapped to `404 Not Found` in `GlobalExceptionHandler`.
- `src/main/java/com/minidrive/dto/FileDownloadPayload.java` — Java 17 `record` carrying `fileName`, `contentType`, `totalSize`, and `StreamingResponseBody`.
- `src/main/java/com/minidrive/service/FileService.java#downloadFile(Long)` — loads metadata and ordered chunks (`chunk_number ASC`), verifies every chunk file exists and is readable on disk *before* committing HTTP headers, and returns a `StreamingResponseBody` reading each chunk with a fixed 8 KB buffer (`O(1)` memory).
- `src/main/java/com/minidrive/controller/FileController.java#downloadFile(Long)` — `GET /api/files/download/{fileId}` setting `Content-Type`, UTF-8 `Content-Disposition` attachment header, and `Content-Length`.

### Web UI & File Management APIs
- `src/main/resources/static/index.html` — single-page frontend served at `http://localhost:8080/` with drag-and-drop upload progress, `409` deduplication banner, SHA-256 copy, search filter, one-click download, and delete.
- `src/main/java/com/minidrive/dto/FileSummaryResponse.java` — Java 17 `record` projected by `FileMetadataRepository.findAllSummariesOrderByCreatedAtDesc()` (single query with `SIZE(f.chunks)`, avoiding `N+1` and `LazyInitializationException`).
- `GET /api/files` & `DELETE /api/files/{fileId}` in `FileController` / `FileService` — lists stored files and deletes DB metadata first (`FilePersistenceService.deleteFileById`) followed by chunk files and empty upload directories on disk.

### Repository Hygiene & Automated Tests
- `.gitignore` — excludes `target/`, `storage/`, `downloaded-*`, `*.bin`, and IDE/OS files.
- `src/test/java/com/minidrive/service/FileServiceTest.java` — 11 JUnit 5 + Mockito unit tests covering 5 MB multi-chunk splitting, exact 5 MB boundaries, duplicate SHA-256 rejection, rollback disk cleanup on DB failure, concurrent duplicate race handling, ordered reassembly, `404` missing file, missing disk chunk detection, listing, and deletion + disk cleanup.
- `src/test/java/com/minidrive/controller/FileControllerTest.java` — 7 `@WebMvcTest` + `MockMvc` tests covering `201 Created`, `409 Conflict`, async `StreamingResponseBody` download headers/bytes, `404 Not Found`, `GET /api/files`, and `DELETE /api/files/{fileId}`.

### Key Architectural Decisions & Invariants (Do Not Break)
- **No `@Data` on JPA Entities:** `FileMetadata` and `FileChunk` use `@Getter`/`@Setter`/`@ToString` with `@ToString.Exclude` on associations.
- **Schema Validation:** `spring.jpa.hibernate.ddl-auto=validate` requires `schema.sql` and JPA entities to stay in sync.
- **Separate Transactional Boundary:** Keep disk I/O in `FileService` outside the DB transaction and DB writes in `FilePersistenceService` (`@Transactional`) to avoid holding HikariCP connections during slow disk writes and to catch commit-time exceptions for disk cleanup.
- **Constant-Memory Streaming (`O(1)`):** Both upload hashing/chunking and download reassembly stream with an 8 KB `byte[]` buffer. Never call `MultipartFile.getBytes()` or `Files.readAllBytes()` on whole files/chunks.
- **DB Connection Release Before Download Streaming:** `FileService.downloadFile` finishes its DB queries (`findById`, `findByFileMetadataIdOrderByChunkNumberAsc`) before `StreamingResponseBody` executes, so HikariCP connections are returned immediately before slow client downloads start.

---

## Running Locally (Windows PowerShell)

```powershell
$env:JAVA_HOME = "C:\Program Files\Eclipse Adoptium\jdk-17.0.21.10002-hotspot"
$env:DB_PASSWORD = "<your-mysql-password>"
& "C:\Users\kotas\AppData\Local\apache-maven-3.9.16\bin\mvn.cmd" spring-boot:run
```

Server starts on `http://localhost:8080` (open in your browser for the Web UI) and connects to `MySQL84` on `localhost:3306` (`mini_drive` database auto-created and schema validated).

### Running Automated Tests
```powershell
$env:JAVA_HOME = "C:\Program Files\Eclipse Adoptium\jdk-17.0.21.10002-hotspot"
& "C:\Users\kotas\AppData\Local\apache-maven-3.9.16\bin\mvn.cmd" test
```

---

## API Reference

### 1. Upload File
- **Endpoint:** `POST /api/files/upload`
- **Content-Type:** `multipart/form-data` (form field: `file`)
- **Responses:**
  - `201 Created`: `FileUploadResponse` JSON
  - `409 Conflict`: `ApiErrorResponse` JSON (`"File already exists (Deduplicated)"`)

```bash
curl -i -X POST http://localhost:8080/api/files/upload \
  -F "file=@/path/to/sample.bin"
```

### 2. Download & Reassemble File
- **Endpoint:** `GET /api/files/download/{fileId}`
- **Responses:**
  - `200 OK`: Binary file stream with `Content-Type`, `Content-Disposition`, and `Content-Length`
  - `404 Not Found`: `ApiErrorResponse` JSON if `fileId` does not exist
  - `500 Internal Server Error`: `ApiErrorResponse` JSON if a chunk file is missing on disk

```bash
curl -o downloaded-sample.bin http://localhost:8080/api/files/download/1
sha256sum /path/to/sample.bin downloaded-sample.bin
```

### 3. List Stored Files
- **Endpoint:** `GET /api/files`
- **Responses:** `200 OK` (`List<FileSummaryResponse>` JSON ordered newest-first)

### 4. Delete File & Disk Chunks
- **Endpoint:** `DELETE /api/files/{fileId}`
- **Responses:**
  - `204 No Content` on successful deletion of DB records and disk chunks
  - `404 Not Found` if `fileId` does not exist

---

## Potential Next Extensions (Optional Roadmap)
1. **Block-Level Deduplication:** Reuse existing `file_chunks` rows by `chunk_hash` (`idx_file_chunks_hash` is already indexed) with reference counting before deleting chunks.
2. **Orphan Chunk Garbage Collector:** Add a `@Scheduled` background job to delete files under `minidrive.storage.chunk-dir` older than a grace period that do not exist in `file_chunks.chunk_path`.
3. **Chunk Integrity Verification on Download:** Re-hash streamed chunks on download or support HTTP `Range` requests (`206 Partial Content`) using `chunk_number` byte offsets.
4. **MySQL Integration Tests:** Add Testcontainers (MySQL) tests covering full JPA + `schema.sql` constraints end-to-end.
