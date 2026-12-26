# Mini-Drive

## 1. Problem Statement

Mini-Drive is a backend file storage system and web UI that stores files in local disk chunks, tracks metadata in MySQL, and supports upload, deduplication, listing, download, and deletion over a REST API.

## 2. Architecture

```text
Browser / REST client
        |
        v
FileController --> FileService
                       |
                       +--> stream SHA-256, deduplicate, split into 5 MB chunks
                       |                           |
                       |                           v
                       |                    Chunk files on disk
                       |                    ./storage/chunks
                       |
                       +--> FilePersistenceService (@Transactional)
                                      |
                                      v
                            MySQL metadata and chunk rows
                             file_metadata + file_chunks

Download: MySQL rows -> FileService validates ordered chunk paths -> disk chunk files
          -> StreamingResponseBody -> FileController -> client
```

`FileService` does streaming, hashing, and disk I/O. `FilePersistenceService` owns database persistence: `saveFileWithChunks` and `deleteFileById` use `@Transactional(rollbackFor = Exception.class)` and `saveAndFlush`/`flush`, keeping disk work outside the DB transaction and exposing commit-time failures for cleanup.

The schema is initialized from `src/main/resources/schema.sql`. `file_metadata` has a unique `sha256_hash CHAR(64)`. `file_chunks` has a foreign key to metadata with `ON DELETE CASCADE`, a unique `(file_id, chunk_number)`, and an index on `chunk_hash`. `FileMetadata` and `FileChunk` have a bidirectional mapping ordered by `chunkNumber ASC`.

## 3. Key API Endpoints and Web UI

- `POST /api/files/upload` accepts `multipart/form-data` field `file`; returns `201 Created` with `FileUploadResponse`, or `409 Conflict` with `ApiErrorResponse` (`File already exists (Deduplicated)`).
- `GET /api/files/download/{fileId}` returns a binary stream with `Content-Type`, UTF-8 `Content-Disposition` attachment, and `Content-Length`; unknown IDs return `404 Not Found`, and missing disk chunks return `500 Internal Server Error`.
- `GET /api/files` returns `List<FileSummaryResponse>` ordered newest-first. `FileMetadataRepository.findAllSummariesOrderByCreatedAtDesc()` projects summaries using `SIZE(f.chunks)` in a single query to avoid N+1 queries and `LazyInitializationException`.
- `DELETE /api/files/{fileId}` returns `204 No Content` after deleting metadata, chunk rows, disk chunk files, and empty upload directories; unknown IDs return `404 Not Found`.
- Static single-page UI at `http://localhost:8080/` (`src/main/resources/static/index.html`) provides drag-and-drop upload progress, a `409` deduplication banner, SHA-256 copy, search filter, one-click download, and delete.

Example API calls:

```bash
curl -i -X POST http://localhost:8080/api/files/upload \
  -F "file=@/path/to/sample.bin"

curl -o downloaded-sample.bin http://localhost:8080/api/files/download/1
sha256sum /path/to/sample.bin downloaded-sample.bin
```

## 4. Guarantees & Engineering Decisions

- Multipart requests and individual uploads are limited to `200MB`. Files are split into `5 MB` chunks, including a final partial chunk when needed. Upload hashing and chunk splitting use an `8 KB` buffer; each chunk has its own SHA-256 hash.
- Whole-file SHA-256 is streamed before writing chunk files. A matching `file_metadata.sha256_hash` is rejected with HTTP `409` before disk writes. The unique DB constraint covers concurrent duplicate races; a losing upload cleans up its written chunks.
- Downloads use `StreamingResponseBody` and an `8 KB` buffer for ordered chunk reassembly, giving `O(1)` application memory with respect to file size. Whole files and chunks are not loaded with `MultipartFile.getBytes()` or `Files.readAllBytes()`.
- Disk I/O is separate from the `@Transactional` DB persistence boundary. This avoids holding HikariCP connections during slow disk writes and allows cleanup after transaction or commit failures.
- Download metadata and ordered chunk rows are loaded before `StreamingResponseBody` runs, returning HikariCP connections before client streaming. Every chunk path is checked for existence and readability before HTTP headers are committed.
- Delete removes DB metadata first, then chunk files and empty upload directories. Database cascade also removes related chunk rows. Entities do not use Lombok `@Data`; associations are excluded from `@ToString`.
- `spring.jpa.hibernate.ddl-auto=validate` checks that schema and entities agree; `spring.sql.init.mode=always` initializes `schema.sql`. `spring.jpa.open-in-view=false` is configured.
- Chunk-level deduplication is not implemented. The `chunk_hash` index exists for a possible block-level deduplication design with reference counting.

## 5. Verified Tests & Build

There are exactly **18 `@Test` methods** in source: 11 JUnit 5 + Mockito service tests in `FileServiceTest`, and 7 `@WebMvcTest` + MockMvc controller tests in `FileControllerTest`. Service coverage includes 5 MB multi-chunk splitting, exact 5 MB boundaries without an empty trailing chunk, duplicate SHA-256 rejection, disk cleanup on DB failure, concurrent duplicate race cleanup, ordered reassembly matching original bytes, missing file (`404`), missing disk chunk detection, listing, and deletion cleanup. Controller coverage includes `201 Created`, `409 Conflict`, async `StreamingResponseBody` headers and bytes, `404 Not Found`, `GET /api/files`, and `DELETE /api/files/{fileId}`.

Requirements: Java 17, Maven, and MySQL 8+ on `localhost:3306`. The JDBC URL targets `mini_drive` as user `root`, with password from `DB_PASSWORD` (default `root`) and `createDatabaseIfNotExist=true`. Spring SQL initialization creates the `file_metadata` and `file_chunks` tables from `src/main/resources/schema.sql`; Hibernate validates them. No separate schema command is required if the configured MySQL user can create the database. The multipart file-size threshold is `2MB`.

Run the verified test suite:

```powershell
mvn clean test
```

Start the application:

```powershell
$env:DB_PASSWORD = "<your-mysql-password>"
mvn spring-boot:run
```

The server listens on `http://localhost:8080`; local chunk storage defaults to `./storage/chunks`.

## 6. Tech Stack

- Java 17
- Spring Boot 3.3.5, Spring Web, Spring Data JPA, Hibernate
- MySQL 8+ and MySQL Connector/J
- Maven
- Lombok (Maven compiler annotation processor)
- JUnit 5, Mockito, Spring Boot Test, `@WebMvcTest`, MockMvc
- Static HTML, CSS, and JavaScript frontend

`pom.xml` uses Spring Boot starters for Web, Data JPA, and Test; the MySQL driver is runtime-scoped and Lombok is optional. `.gitignore` excludes `target/`, `storage/`, `downloaded-*`, `*.bin`, and IDE/OS files. The current test suite does not include MySQL integration tests.

Previously identified optional extensions are block-level deduplication with reference counting, an orphan chunk garbage collector for unreferenced files under `minidrive.storage.chunk-dir`, download-time chunk integrity verification or HTTP Range (`206 Partial Content`) support, and MySQL integration tests with Testcontainers.
