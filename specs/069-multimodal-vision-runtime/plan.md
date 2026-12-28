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
│   └── ModelCapability.java                 # MODIFY: add boolean supportsVision + override() (preserve 6/7-arg ctors)
├── session/
│   ├── SessionMessage.java                  # MODIFY: optional List<ContentPart> parts (@JsonInclude(NON_EMPTY), preserve 5/6-arg ctors)
│   └── Session.java                         # MODIFY: appendUserMessage(content, images) & preserve ToolResult attachments in SessionMessage.tool(...)
├── agent/
│   └── AgentService.java                    # MODIFY: overload/RunContext handoff for multimodal user images
├── tool/
│   └── ToolResult.java                      # MODIFY: add List<MediaAttachment> attachments (preserve legacy ctor)
├── prompt/
│   ├── TokenEstimator.java / CalibratingTokenEstimator.java # MODIFY: default estimateImageTokens(detailLevel) (low=85, auto=512, high=1024)
│   └── PromptBuilder.java                   # MODIFY: count images in mandatory/totalInput/raw; apply retainRecentImageTurns; emit paired visual observation inside same HistoryUnit
└── react/
    └── ReActLoop.java                       # MODIFY: preserve ToolResult attachments onto SessionMessage.tool(...)

qualityos-storage/src/main/
├── resources/db/migration/
│   ├── sqlite/V26__media_attachments.sql         # NEW (created_at INTEGER, owner_principal_id TEXT)
│   └── postgresql/V26__media_attachments.sql     # NEW (created_at TIMESTAMPTZ, session_id VARCHAR(255), owner_principal_id VARCHAR(128))
└── java/com/qualityos/storage/media/
    ├── MediaAttachmentEntity.java                # NEW JPA entity
    ├── MediaAttachmentRepository.java            # NEW Spring Data JPA repo
    └── LocalManagedMediaStore.java               # NEW streaming file store + JPA metadata (file I/O outside tx; delete orphan file on DB error; toRealPath + !isSymbolicLink)

qualityos-provider/src/main/java/com/qualityos/provider/
├── ProvidersProperties.java                      # MODIFY: ModelConfig optional Boolean supportsVision
├── ConfiguredModelCapabilityRegistry.java        # MODIFY: mark supportsVision=true on vision models (gpt-4o, gemini, qwen-vl, claude-3.5+)
├── SpringAiMessageMapper.java                    # MODIFY: read MediaStore bytes on demand -> org.springframework.ai.content.Media
└── SpringAiProviderServiceImpl.java              # MODIFY: enforce supportsVision in requireCapability() (4-arg ModelCapabilityViolationException); inject optional MediaStore; serialize OpenAI streaming appendWireMessage() image_url data URI array

qualityos-tool/src/main/java/com/qualityos/tool/mcp/
├── McpClientService.java                         # MODIFY: wire optional MediaStore & MediaSecurityValidator into McpToolAdapter (via ToolConfiguration)
└── McpToolAdapter.java                           # MODIFY: pre-check Base64 length (anti-OOM) -> decode -> validate -> MediaStore.save -> attach to ToolResult + lightweight placeholder text (NEVER String.valueOf(ImageContent))

qualityos-boot/src/main/java/com/qualityos/boot/
├── provider/ProviderConfiguration.java           # MODIFY: inject ObjectProvider<MediaStore> into SpringAiProviderServiceImpl
└── tool/ToolConfiguration.java                   # MODIFY: inject ObjectProvider<MediaStore> & MediaSecurityValidator into McpClientService

qualityos-web/src/main/
├── java/com/qualityos/web/
│   ├── api/MediaApiController.java               # NEW POST /api/v1/media (multipart + session auth), streaming GET /api/v1/media/{mediaId} (project + session/owner auth)
│   ├── api/RunApiController.java / SessionApiController.java + dto/*  # MODIFY: mediaIds[] on StartRunRequest & SendMessageRequest (and sync POST /api/v1/runs if present); MessageView optional attachments
│   └── GlobalExceptionHandler.java               # MODIFY: MediaValidationException -> 400
└── frontend/src/
    ├── api/media.ts                              # NEW upload & authenticated blob preview helper importing scopeHeaders() & bearerToken() from ./client
    └── pages/SessionsPage.vue                    # MODIFY: drag/paste upload + safe <img> thumbnails (ZERO v-html; revoke object URLs on unmount AND session switch)

qualityos-cli/src/main/java/com/qualityos/cli/command/
└── RunCommand.java                               # MODIFY: repeatable --image <path> validated in Stage A (exit 2, mutually exclusive w/ --resume; preserve 13-arg SingleRunRequest ctor)
```

## Ordinary-Model Execution Guardrails

1. **Spring AI 1.1.8 `Media` & OpenAI Streaming Wire Path**: Use `org.springframework.ai.content.Media.builder().mimeType(MimeTypeUtils.parseMimeType(mime)).data(bytes).build()` in `SpringAiMessageMapper` AND serialize OpenAI multimodal JSON content array `[{"type":"text",...},{"type":"image_url","image_url":{"url":"data:<mime>;base64,...","detail":...}}]` in `SpringAiProviderServiceImpl.appendWireMessage(...)` (streaming path bypasses `SpringAiMessageMapper`!).
2. **Never store Base64 in `sessions.messages_json` or `tool_invocations.result_json`**: Jackson serialization of `SessionMessage`/`ChatMessage` MUST serialize `ImagePart` metadata ONLY; `McpToolAdapter.renderContent(...)` MUST emit `[image attachment: mediaId=..., mime=..., bytes=...]` and NEVER `String.valueOf(ImageContent)`.
3. **File I/O outside DB transaction & orphan cleanup**: In `LocalManagedMediaStore.save(...)`, validate Magic Bytes, compute streaming SHA-256, and write temp-then-atomic-move to managed storage BEFORE inserting the JPA metadata row; delete the disk file in a `catch` block if DB persistence fails. Validate `mediaId` regex `^med_[0-9a-f]{16,32}$` + `toRealPath().startsWith(root.toRealPath())` + `!Files.isSymbolicLink(resolved)`.
4. **Vue security**: Import `scopeHeaders()` and `bearerToken()` from `./client` in `src/api/media.ts`; use `URL.createObjectURL(blob)` for `<img :src>` previews (never embed tokens in query strings and never use `v-html`), and revoke object URLs both on `onUnmounted` AND when switching sessions. Clarify blank-text-with-image consistently in `SessionsPage.vue` `canSend` and backend `ApiConstraints`.
5. **Build & Verify**: `npm ci && npm run build` in `qualityos-web/src/main/frontend`, then `mvn -B spotless:apply && mvn -B clean verify`.

## Complexity Tracking

No Constitution violations.
