# Interface Contracts: PRD-Q04 (`069-multimodal-vision-runtime`)

## 1. Media REST API

### `POST /api/v1/media`
- Content-Type: `multipart/form-data`
- Form parts: `file` (required binary), optional `sessionId`, `altText`, `detailLevel` (`low|auto|high`, default `auto`).
- Headers: Bearer token + `X-Project-Id` / `X-Env`.
- Validations: Magic Bytes match `image/png`, `image/jpeg`, or `image/webp`; size `<= qualityos.media.max-bytes` (default `5242880`).
- Success (`201 Created`, 5-field `ApiResponse`):
  ```json
  { "code": 0, "message": "ok", "data": { "mediaId": "med_...", "mimeType": "image/png", "sizeBytes": 1234, "sha256": "...", "projectId": "order", "env": "fat" }, "timestamp": "...", "traceId": "..." }
  ```
- Failures: `400 Bad Request` (invalid Magic Bytes / MIME / oversized), `403 Forbidden` (unauthorized project/env).

### `GET /api/v1/media/{mediaId}`
- Streams raw image bytes with `Content-Type: <mimeType>`, `Cache-Control: no-store`, `X-Content-Type-Options: nosniff`.
- Enforces principal's `allowedProjects`/`allowedEnvs` and active `(projectId, env)` match; mismatch returns `403 Forbidden`.

## 2. Multimodal Run / Session Message Extension
- `POST /api/v1/runs` and `POST /api/v1/sessions/{id}/messages` accept optional `"mediaIds": ["med_..."]` (max `qualityos.media.max-images-per-request`, default `8`).
- Exceeding count -> `400`; referencing another project's `mediaId` -> `403`; target model `supportsVision == false` -> `400` (`VISION_NOT_SUPPORTED`, 0 LLM calls).

## 3. CLI Contract
```bash
qos-agent run --agent qa-ui --message "Check login dialog alignment" --image ./shot1.png --image ./shot2.png --output json
```
- Repeatable `--image <path>`; validates file existence, regular file (not directory), size limit, and Magic Bytes before calling provider.

## 4. Configuration (`application.yaml`)
```yaml
qualityos:
  media:
    max-bytes: 5242880
    max-images-per-request: 8
    retain-recent-image-turns: 2
    tokens:
      low: 85
      auto: 512
      high: 1024
```
