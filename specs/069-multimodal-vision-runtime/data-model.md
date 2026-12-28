# Data Model: PRD-Q04 (`069-multimodal-vision-runtime`)

## 1. Domain Models (`qualityos-core`)

### `ContentPart` (`com.qualityos.core.media.ContentPart`)
- Sealed interface permitting `TextPart` and `ImagePart`, with Jackson polymorphic type info (`@JsonTypeInfo(use = NAME, property = "type")` -> `"text"` / `"image"`).
- `TextPart(String text)`
- `ImagePart(String mediaId, String mimeType, String detailLevel, String altText, long sizeBytes, String sha256)`:
  - `mimeType`: one of `image/png`, `image/jpeg`, `image/webp`
  - `detailLevel`: one of `low`, `auto`, `high` (default `"auto"`)
  - `sizeBytes`: `1 <= sizeBytes <= maxBytes` (default 5,242,880)

### `MediaAttachment` (`com.qualityos.core.media.MediaAttachment`)
- `String mediaId` (`^med_[0-9a-f]{16,32}$`)
- `String projectId`, `String env`
- `String sessionId` (nullable), `String runId` (nullable), `String ownerPrincipalId` (nullable)
- `String mimeType`, `long sizeBytes`, `String sha256`, `String storageKey`
- `Instant createdAt`

## 2. Database Schema — Dual-Track Flyway `V26__media_attachments.sql`

### SQLite (`qualityos-storage/src/main/resources/db/migration/sqlite/V26__media_attachments.sql`)
```sql
CREATE TABLE IF NOT EXISTS media_attachments (
    media_id           TEXT    PRIMARY KEY,
    project_id         TEXT    NOT NULL DEFAULT 'default',
    env                TEXT    NOT NULL DEFAULT 'local',
    session_id         TEXT,
    run_id             TEXT,
    owner_principal_id TEXT,
    mime_type          TEXT    NOT NULL,
    size_bytes         INTEGER NOT NULL,
    sha256             TEXT    NOT NULL,
    storage_key        TEXT    NOT NULL,
    created_at         INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_media_attachments_project_env ON media_attachments (project_id, env, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_media_attachments_session ON media_attachments (session_id);
CREATE INDEX IF NOT EXISTS idx_media_attachments_run ON media_attachments (run_id);
```

### PostgreSQL (`qualityos-storage/src/main/resources/db/migration/postgresql/V26__media_attachments.sql`)
```sql
CREATE TABLE IF NOT EXISTS media_attachments (
    media_id           VARCHAR(64)  PRIMARY KEY,
    project_id         VARCHAR(64)  NOT NULL DEFAULT 'default',
    env                VARCHAR(64)  NOT NULL DEFAULT 'local',
    session_id         VARCHAR(255),
    run_id             VARCHAR(128),
    owner_principal_id VARCHAR(128),
    mime_type          VARCHAR(64)  NOT NULL,
    size_bytes         BIGINT       NOT NULL,
    sha256             VARCHAR(64)  NOT NULL,
    storage_key        VARCHAR(512) NOT NULL,
    created_at         TIMESTAMPTZ  NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_media_attachments_project_env ON media_attachments (project_id, env, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_media_attachments_session ON media_attachments (session_id);
CREATE INDEX IF NOT EXISTS idx_media_attachments_run ON media_attachments (run_id);
```
