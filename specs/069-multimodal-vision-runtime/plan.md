# Implementation Plan: Multimodal Messages & Vision Attachments Runtime (PRD-Q04)

**Branch**: `069-multimodal-vision-runtime` | **Date**: 2026-12-28 | **Spec**: [spec.md](./spec.md)

## Summary

Upgrade `ChatMessage` and `ToolResult` with sealed `ContentPart` (`TextPart` / `ImagePart`) and `MediaAttachment`, introduce managed `media_attachments` storage (Flyway **V26**, local managed files under `<workspace>/media/<projectId>/<env>/`), enforce `ModelCapability.supportsVision` upfront, account for image tokens in `PromptBuilder`, wire multimodal translation in `SpringAiMessageMapper` and MCP `ImageContent` ingestion in `McpToolAdapter`, and add `POST/GET /api/v1/media`, CLI `--image`, and safe Vue console upload/preview.

## Technical Context

- **Language/Version**: JDK 21
- **Primary Dependencies**: Spring Boot 3.5.16, Spring AI 1.1.8 (`org.springframework.ai.content.Media` / `UserMessage`), MCP Java SDK 1.1.4 (`ImageContent`), Vue 3 + TypeScript + Vite
- **Storage**: SQLite & PostgreSQL (`V26__media_attachments.sql`) + managed local media files under `<workspace>/media/`
- **Testing**: JUnit 5, MockMvc, `mvn -B clean verify`, `npm ci && npm run build`
- **Constraints**:
  - Streaming SHA-256 and file writes MUST happen outside `@Transactional` DB transactions (never pin virtual threads or hold DB connections during disk I/O)
  - Magic Bytes verification required (`PNG: 89 50 4E 47 0D 0A 1A 0A`, `JPEG: FF D8 FF`, `WEBP: RIFF....WEBP`)
  - Zero `v-html` in Vue frontend; validate realpath containment on managed media directory

## Constitution Check

| Principle | Compliance | Notes |
| --- | --- | --- |
| I–III. JDK 21 / ReAct / Spring AI half-only | PASS | Spring AI used only for multimodal `Media` protocol mapping |
| IV–V. Provider & Single `qualityos-tool` | PASS | MCP image ingestion stays inside `qualityos-tool/mcp` |
| VI–VII. Audit & Sandbox | PASS | Managed media enforces canonical path containment; no unvetted URL fetches |
| VIII. Dependency inversion | PASS | `ContentPart`, `MediaAttachment`, `MediaStore` interfaces live in `qualityos-core/media` |
| IX. Demonstrable stories | PASS | `TC-Q04-01`..`06` automate every story and edge case |

## Project Structure

```text
qualityos-core/src/main/java/com/qualityos/core/
├── media/
│   ├── ContentPart.java                     # NEW sealed interface permits TextPart, ImagePart
│   ├── TextPart.java                        # NEW record(String text)
│   ├── ImagePart.java                       # NEW record(mediaId, mimeType, detailLevel, altText, sizeBytes, sha256)
│   ├── MediaAttachment.java                 # NEW immutable metadata record
│   ├── MediaStore.java                      # NEW SPI (save, findById, openStream, delete)
│   ├── MediaSecurityValidator.java          # NEW Magic Bytes + MIME allowlist + maxBytes + maxCount check
│   └── MediaValidationException.java        # NEW unchecked -> HTTP 400
├── provider/
│   ├── ChatMessage.java                     # MODIFY: add List<ContentPart> parts (preserve String content compat)
│   └── ModelCapability.java                 # MODIFY: add boolean supportsVision (preserve legacy ctor)
├── tool/
│   └── ToolResult.java                      # MODIFY: add List<MediaAttachment> attachments (preserve legacy ctor)
├── prompt/
│   ├── TokenEstimator.java                  # MODIFY: estimateImageTokens(detailLevel) (low=85, auto=512, high=1024)
│   └── PromptBuilder.java                   # MODIFY: include image tokens in budget; degrade older turns to text placeholders
└── react/
    └── ReActLoop.java                       # MODIFY: check supportsVision gate before provider call; forward ToolResult attachments

qualityos-storage/src/main/
├── resources/db/migration/
│   ├── sqlite/V26__media_attachments.sql         # NEW
│   └── postgresql/V26__media_attachments.sql     # NEW
└── java/com/qualityos/storage/media/
    ├── MediaAttachmentEntity.java                # NEW JPA entity
    ├── MediaAttachmentRepository.java            # NEW Spring Data JPA repo
    └── LocalManagedMediaStore.java               # NEW streaming file store + JPA metadata (file I/O outside tx)

qualityos-provider/src/main/java/com/qualityos/provider/
├── BuiltinModelCapabilities.java                 # MODIFY: mark supportsVision=true on vision models (gpt-4o, gemini, qwen-vl, claude-3.5+)
└── SpringAiMessageMapper.java                    # MODIFY: read MediaStore bytes on demand -> Spring AI Media

qualityos-tool/src/main/java/com/qualityos/tool/mcp/
└── McpToolAdapter.java                           # MODIFY: decode MCP ImageContent -> validate -> MediaStore.save -> attach to ToolResult

qualityos-web/src/main/
├── java/com/qualityos/web/
│   ├── api/MediaApiController.java               # NEW POST /api/v1/media (multipart), GET /api/v1/media/{mediaId}
│   ├── api/RunApiController.java / SessionApiController.java  # MODIFY: accept optional mediaIds[]
│   └── GlobalExceptionHandler.java               # MODIFY: MediaValidationException -> 400
└── frontend/src/
    ├── api/media.ts                              # NEW upload & authenticated blob preview helper
    └── pages/SessionsPage.vue                    # MODIFY: drag/paste upload + safe <img> thumbnails (ZERO v-html)

qualityos-cli/src/main/java/com/qualityos/cli/command/
└── RunCommand.java                               # MODIFY: repeatable --image <path> option
```

## Ordinary-Model Execution Guardrails

1. **Spring AI 1.1.8 `Media` import check**: Verify the exact `Media` class (`org.springframework.ai.content.Media` vs `org.springframework.ai.model.Media`) via existing `qualityos-provider` imports or `javap` before writing `SpringAiMessageMapper` changes.
2. **Never store Base64 in `sessions.messages_json`**: Jackson serialization of `ChatMessage` MUST serialize `ImagePart` metadata (`mediaId`, `mimeType`, `detailLevel`, `sizeBytes`, `sha256`) ONLY — bytes are loaded lazily in `SpringAiMessageMapper` via `MediaStore.openStream(mediaId)`.
3. **File I/O outside DB transaction**: In `LocalManagedMediaStore.save(...)`, validate Magic Bytes, compute streaming SHA-256, and write temp-then-atomic-move to managed storage BEFORE inserting the JPA metadata row.
4. **Vue security**: Use `URL.createObjectURL(blob)` fetched with Bearer token + `X-Project-Id`/`X-Env` for `<img :src>` previews (never embed tokens in query strings and never use `v-html`), and revoke object URLs on unmount.
5. **Build & Verify**: `npm ci && npm run build` in `qualityos-web/src/main/frontend`, then `mvn -B spotless:apply && mvn -B clean verify`.

## Complexity Tracking

No Constitution violations.
