# Feature Specification: Multimodal Messages & Vision Attachments Runtime

**Feature Branch**: `069-multimodal-vision-runtime`

**Created**: 2026-12-28

**Status**: Ready for Implementation

**Input**: PRD-Q04 (`docs/requirements/qualityos/Q04-multimodal-vision-runtime.md`) — Add end-to-end multimodal image understanding for QA screenshots, UI diffs, and MCP screenshot tools (`@playwright/mcp`), backed by managed `media_attachments` storage (Flyway V26), upfront `supportsVision` capability gating, image token budgeting & history degradation, strict MIME/Magic-Bytes/project-scoping security, CLI `--image`, and Vue debug console upload & preview.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Managed Media Storage & Security Validation (Priority: P1)

As a QA engineer or platform service, I want to upload or register screenshots (`image/png`, `image/jpeg`, `image/webp`) as managed media attachments validated by real Magic Bytes and size limits, isolated by `(projectId, env)`, without ever storing large Base64 blobs in session or audit JSON columns.

**Why this priority**: Prevents SQLite bloat, JVM OOM, SSRF, spoofed file uploads, and cross-project screenshot leaks before vision requests flow through the runtime.

**Independent Test**: `TC-Q04-04` passes — spoofed `.png` script returns `400`, oversized file returns `400`, exceeding max image count returns `400`, cross-project `GET /api/v1/media/{mediaId}` returns `403`, and `sessions.messages_json` stores only `mediaId` metadata.

**Acceptance Scenarios**:

1. **Given** a valid PNG/JPEG/WebP image within the configured size cap (default 5 MiB), **When** uploaded via `POST /api/v1/media`, **Then** the server verifies Magic Bytes, streams SHA-256 outside DB transactions, stores the file in a managed directory, persists a `media_attachments` row tagged with `(projectId, env)`, and returns `mediaId`.
2. **Given** a text script renamed to `.png` or an image exceeding `maxBytes`, **When** uploaded, **Then** the server rejects it with `400 Bad Request` without storing bytes.
3. **Given** a media attachment belongs to `(proj-A, fat)`, **When** a token authorized only for `(proj-B, fat)` calls `GET /api/v1/media/{mediaId}`, **Then** the server returns `403 Forbidden`.

---

### User Story 2 - Vision Capability Gate, Multimodal Provider Mapping & Token Budgeting (Priority: P1)

As a QA engineer submitting UI screenshots to a vision-capable Agent, I want pure-text models to fail fast before calling upstream (`0` LLM calls), vision models to receive properly encoded multimodal `Media` parts, and older conversation screenshots to degrade gracefully into text placeholders under context budget pressure.

**Why this priority**: Guarantees zero silent image drops, protects against wasted API calls, and keeps multi-turn vision sessions within context limits.

**Independent Test**: `TC-Q04-01`, `TC-Q04-02`, and `TC-Q04-05` pass — non-vision model rejects with `400` and `0` upstream calls; vision model receives `Media` parts while DB stores only `mediaId`; budget trimming degrades older turn images while keeping current turn images intact.

**Acceptance Scenarios**:

1. **Given** the target model has `supportsVision = false`, **When** a request includes any `ImagePart`, **Then** `SpringAiProviderServiceImpl.requireCapability(...)` throws 4-arg `ModelCapabilityViolationException(provider, model, "VISION_NOT_SUPPORTED", message)` (HTTP `400`) and upstream provider invocation count is `0`.
2. **Given** the target model has `supportsVision = true`, **When** a user sends text + uploaded PNG, **Then** `SpringAiMessageMapper` (sync) and `SpringAiProviderServiceImpl.appendWireMessage` (OpenAI streaming) transmit the image to the provider while `sessions.messages_json` persists only `mediaId` metadata (no Base64).
3. **Given** a multi-turn session accumulates multiple images exceeding the context token budget, **When** `PromptBuilder` compacts history, **Then** older turns degrade images to text placeholders (`[image: mediaId]`) without splitting atomic `HistoryUnit`s, preserving the current turn's images; if required segments + current images still exceed the window, fail with `CONTEXT_BUDGET_EXCEEDED`.

---

### User Story 3 - MCP Screenshot Tool Loop, CLI `--image` & Vue Console Preview (Priority: P2)

As a UI automation engineer running Playwright MCP or CLI diagnostics, I want `ImageContent` returned by MCP tools to auto-register as `media_attachments` and feed into the next ReAct vision turn, plus support `--image <path>` in CLI and safe drag/paste preview in Vue `/admin/`.

**Why this priority**: Closes the end-to-end Playwright screenshot → visual assertion / failure triage loop.

**Independent Test**: `TC-Q04-03` and `TC-Q04-06` pass, and Vue frontend builds cleanly with zero `v-html`.

**Acceptance Scenarios**:

1. **Given** an MCP tool returns `ImageContent(image/png)`, **When** `McpToolAdapter` processes the tool result, **Then** it registers a managed `media_attachments` record, attaches `MediaAttachment` to `ToolResult`, and the next ReAct iteration delivers that screenshot to the vision model.
2. **Given** a user runs `qos-agent run --agent qa-ui --image ./shot.png -m "check layout" --output json`, **When** executed against a vision-capable model, **Then** the command validates the local path & MIME, runs cleanly, and exits `0`.
3. **Given** a user pastes or uploads a screenshot in Vue `/admin/` Sessions page, **When** sent, **Then** it uploads via `POST /api/v1/media`, submits the `mediaId`, and renders safe thumbnail previews via `<img :src>` with zero `v-html`.

---

### Edge Cases

- What if a request attaches more than `maxImagesPerRequest` (default 8)? Reject with `400 Bad Request` before LLM call.
- What if a caller passes an arbitrary external image URL? Rejected by default (no unvetted SSRF fetch); only registered `mediaId`s are accepted unless fetched through a sandbox-enforced tool.
- What if existing v0.2.0 plain-text `sessions.messages_json` rows are loaded after V26? Deserialization remains 100% backward-compatible with zero migration of old JSON payloads.

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: System MUST define sealed `ContentPart` (`TextPart`, `ImagePart`) and extend `ChatMessage`, `SessionMessage`, `Session`, `MessageView`, and `ToolResult` with optional multimodal parts / `List<MediaAttachment>` while preserving all existing plain-text constructors and JSON serialization compatibility.
- **FR-002**: System MUST add `boolean supportsVision` to `ModelCapability` / `ConfiguredModelCapabilityRegistry` and enforce an upfront gate inside `SpringAiProviderServiceImpl.requireCapability(...)` throwing 4-arg `ModelCapabilityViolationException(provider, model, "VISION_NOT_SUPPORTED", message)` (`400`, 0 upstream calls) whenever images are present and `supportsVision == false`.
- **FR-003**: System MUST persist managed media metadata via dual-track Flyway `V26__media_attachments.sql` (PG `created_at` as `TIMESTAMPTZ`, `session_id` as `VARCHAR(255)`), validating MIME allowlist (`image/png`, `image/jpeg`, `image/webp`), Magic Bytes, per-image byte limit (default 5 MiB), per-request image count (default 8), and streaming SHA-256 outside DB transactions (deleting orphan disk files if DB insert fails).
- **FR-004**: `sessions.messages_json` and `tool_invocations.result_json` MUST store lightweight `mediaId` metadata only — NEVER raw Base64 image payloads (`McpToolAdapter` MUST never pass `ImageContent` through `String.valueOf(c)`).
- **FR-005**: `PromptBuilder` MUST include image token estimates (configurable by `detailLevel = low | auto | high`) in `mandatory`, `totalInput`, AND EMA `raw` prompt calibration, enforce `retainRecentImageTurns`, and degrade older history images to text placeholders before dropping `HistoryUnit`s.
- **FR-006**: `SpringAiMessageMapper` (sync) AND `SpringAiProviderServiceImpl.appendWireMessage` (OpenAI streaming) MUST translate `TextPart` + `ImagePart` into multimodal payloads on demand from `MediaStore`; `McpToolAdapter` MUST pre-check Base64 length, ingest MCP `ImageContent` into managed `media_attachments`, and feed it inside the same `HistoryUnit` on subsequent ReAct turns.
- **FR-007**: System MUST expose `POST /api/v1/media` and streaming `GET /api/v1/media/{mediaId}` with strict `(projectId, env)`, session, and principal authorization (`403`), accept `mediaIds[]` on real session/run endpoints (`StartRunRequest`, `SendMessageRequest`, and sync `POST /api/v1/runs` if present), CLI `qos-agent run --image <path>` (Stage-A validated, exit 2 on bad input, mutually exclusive with `--resume`), and Vue console upload/thumbnail support with zero `v-html`.

### Key Entities

- **ContentPart**: Sealed interface with `TextPart(text)` and `ImagePart(mediaId, mimeType, detailLevel, altText, sizeBytes, sha256)`.
- **MediaAttachment**: Persisted managed attachment record linked to `(projectId, env, sessionId, runId, storageKey, mimeType, sizeBytes, sha256)`.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: 100% of vision requests sent to `supportsVision=false` models fail with `400` and `0` upstream provider calls.
- **SC-002**: `0` Base64 image blobs appear in `sessions.messages_json` or `tool_invocations.result_json`.
- **SC-003**: 100% of spoofed-header, oversized, over-count, and cross-project media requests are rejected (`400`/`403`).
- **SC-004**: `TC-Q04-01` through `TC-Q04-06` and all existing 019/020 plain-text regressions pass with `0` failures.

## Assumptions

- Depends on Q02 (`067-dual-mode-project-isolation`) for `ProjectContext(projectId, env)`.
- Flyway version is **V26** (`V26__media_attachments.sql`), shifted per `docs/requirements/qualityos/README.md`.
- Native audio/video decoding is out of scope (video traces are archived as files in Q05).
