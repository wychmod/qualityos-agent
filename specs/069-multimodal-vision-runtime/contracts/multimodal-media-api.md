# Interface Contracts: PRD-Q04 (`069-multimodal-vision-runtime`)

## 1. Media REST API

### `POST /api/v1/media`
- Content-Type: `multipart/form-data`
- Form parts: `file` (required binary), optional `sessionId`, `altText`, `detailLevel` (`low|auto|high`, default `auto`).
- Headers: Bearer token + `X-Project-Id` / `X-Env` (`AccessAuthorizer.requireAuthenticated` in enforced mode). If `sessionId` is supplied, MUST validate `sessionManager.get(sessionId)` + `authorizer.requireSessionAccess(principal, session, SessionAction.RUN)` (`403`/`404`).
- Validations: Magic Bytes match `image/png`, `image/jpeg`, or `image/webp`; size `<= qualityos.media.max-bytes` (default `5242880`; note `spring.servlet.multipart.max-file-size` is `25MB`, so payloads between `max-bytes` and `25MB` return `400` from `MediaSecurityValidator`).
- Success (`201 Created`, 5-field `ApiResponse`):
  ```json
  { "code": 0, "message": "ok", "data": { "mediaId": "med_...", "mimeType": "image/png", "sizeBytes": 1234, "sha256": "...", "projectId": "order", "env": "fat" }, "timestamp": "...", "traceId": "..." }
  ```
- Failures: `400 Bad Request` (invalid Magic Bytes / MIME / oversized), `401 Unauthorized`, `403 Forbidden` (unauthorized project/env or session).

### `GET /api/v1/media/{mediaId}`
- Validates `mediaId` against `^med_[0-9a-f]{16,32}$` (`400` on invalid/path traversal).
- Streams raw image bytes via `StreamingResponseBody` / `Resource` (outside DB transactions) with `Content-Type: <mimeType>`, `Cache-Control: no-store`, `X-Content-Type-Options: nosniff`.
- Enforces `DefaultAccessAuthorizer.matchesProjectScope(principal, attachment.projectId(), attachment.env())` AND (if `sessionId != null`) `requireSessionAccess(principal, session, SessionAction.READ)` (or `ownerPrincipalId` match when `enforced=true`); mismatch returns `403 Forbidden`.

## 2. Multimodal Run / Session Message Extension
- Extend existing endpoints: `POST /api/v1/sessions/{id}/runs/stream` & `POST /api/v1/agents/{name}/session/runs/stream` (`StartRunRequest`), `POST /api/v1/sessions/{id}/messages` (`SendMessageRequest`), and sync `POST /api/v1/runs` (from Q03) to accept optional `"mediaIds": ["med_..."]` (max `qualityos.media.max-images-per-request`, default `8`).
- Reconcile scope via `ProjectScopeRequestSupport.reconcile(...)`; exceeding count or invalid `mediaId` format -> `400`; referencing another project's or unauthorized session's `mediaId` -> `403`; target model `supportsVision == false` -> `400` (`ModelCapabilityViolationException(..., "VISION_NOT_SUPPORTED", ...)`, 0 LLM calls).
- `MessageView` adds optional `List<MediaRefView> attachments` (preserving 4-arg compat constructor) so Vue `SessionsPage.vue` renders historical thumbnails.

## 3. CLI Contract
```bash
qos-agent run --agent qa-ui --message "Check login dialog alignment" --image ./shot1.png --image ./shot2.png --output json
```
- Repeatable `--image <path>`; validated in Stage A (zero Spring boot, mutually exclusive with `--resume`): rejects missing/directory/oversized/`> maxImagesPerRequest`/bad Magic Bytes with `SingleRunExitCode.INPUT_ERROR` (`2`).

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
