# Tasks: Multimodal Messages & Vision Attachments Runtime (PRD-Q04)

**Input**: Design documents from `specs/069-multimodal-vision-runtime/`
**Prerequisites**: `plan.md`, `spec.md`, `research.md`, `data-model.md`, `contracts/multimodal-media-api.md`

## Mandatory Execution Guardrails
- Never persist raw Base64 image bytes into `sessions.messages_json` or `tool_invocations.result_json` (`McpToolAdapter` MUST never call `String.valueOf(ImageContent)`).
- Perform streaming SHA-256 and disk writes OUTSIDE `@Transactional` DB transactions (delete orphan file if DB insert fails); no `synchronized` around file I/O.
- PostgreSQL `V26` MUST use `TIMESTAMPTZ` for `created_at` and `VARCHAR(255)` for `session_id` (NEVER `BIGINT` for `Instant`).
- Zero `v-html` in Vue frontend; import `scopeHeaders()`/`bearerToken()` from `./client`; run `npm ci && npm run build` in `qualityos-web/src/main/frontend`.
- Run `mvn -B spotless:apply && mvn -B clean verify` from repo root and count tests from `qualityos-*/target/**/TEST-*.xml`.

---

## Phase 1: Foundational Media Domain & V26 Storage

- [ ] T001 [P] Create `ContentPart` (sealed), `TextPart`, `ImagePart`, `MediaAttachment` (including `ownerPrincipalId`), `MediaValidationException`, and `MediaStore` SPI in `qualityos-core/src/main/java/com/qualityos/core/media/`
- [ ] T002 [P] Create `MediaSecurityValidator` checking Magic Bytes (PNG/JPEG/WebP), MIME allowlist, `maxBytes` (default 5 MiB), `maxImagesPerRequest` (default 8), and `^med_[0-9a-f]{16,32}$` format in `qualityos-core/src/main/java/com/qualityos/core/media/MediaSecurityValidator.java`
- [ ] T003 Create dual-track Flyway migrations in `qualityos-storage/src/main/resources/db/migration/sqlite/V26__media_attachments.sql` (`INTEGER` `created_at`) and `qualityos-storage/src/main/resources/db/migration/postgresql/V26__media_attachments.sql` (`TIMESTAMPTZ` `created_at`, `VARCHAR(255)` `session_id`, `owner_principal_id`)
- [ ] T004 Implement `MediaAttachmentEntity`, `MediaAttachmentRepository`, and `LocalManagedMediaStore` (`toRealPath().startsWith(root.toRealPath())`, `!Files.isSymbolicLink`, streaming SHA-256 and atomic disk write outside DB tx, delete orphan disk file on DB save failure) in `qualityos-storage/src/main/java/com/qualityos/storage/media/`
- [ ] T005 [P] Add V26 migration (including PostgreSQL V26 DDL parity check) and `LocalManagedMediaStore` unit/storage test in `qualityos-storage/src/test/java/com/qualityos/storage/media/LocalManagedMediaStoreTest.java`

---

## Phase 2: User Story 1 - Managed Media API & Security Validation (Priority: P1) 🎯 MVP

**Goal**: Secure `POST /api/v1/media` & streaming `GET /api/v1/media/{mediaId}` rejecting spoofed/oversized/cross-project/cross-session/path-traversal requests.
**Independent Test**: `TC-Q04-04` passes.

- [ ] T006 [US1] Create `MediaApiController` (`POST /api/v1/media` checking `AccessAuthorizer` + optional `sessionId` `SessionAction.RUN`; streaming `GET /api/v1/media/{mediaId}` with `X-Content-Type-Options: nosniff`, `Cache-Control: no-store`, `DefaultAccessAuthorizer.matchesProjectScope`, and session/owner authorization) and map `MediaValidationException` -> `400` in `GlobalExceptionHandler` in `qualityos-web/src/main/java/com/qualityos/web/`
- [ ] T007 [US1] Add `qualityos.media.*` properties (`max-bytes`, `max-images-per-request`, `retain-recent-image-turns`, `tokens.*`) in `qualityos-boot/src/main/resources/application.yaml` and wire `MediaStore` & `MediaSecurityValidator` beans in `qualityos-boot`
- [ ] T008 [P] [US1] Implement `TC-Q04-04` security test covering all 6 negative cases: spoofed PNG script -> 400, oversized (`maxBytes < size < 25MB`) -> 400, `>8` `mediaIds` -> 400, cross-project `GET /api/v1/media/{id}` -> 403, cross-project/cross-session `mediaIds` in run/message -> 403, and path-traversal `mediaId` -> 400/404 in `qualityos-web/src/test/java/com/qualityos/web/api/MediaApiSecurityTest.java`

---

## Phase 3: User Story 2 - Vision Capability Gate, Provider Mapping & Budgeting (Priority: P1)

**Goal**: Non-vision models rejected with 0 upstream calls; vision models receive multimodal payloads (sync + OpenAI streaming) while DB stores only `mediaId`; older turn images degrade cleanly under budget pressure.
**Independent Test**: `TC-Q04-01`, `TC-Q04-02`, `TC-Q04-05` pass.

- [ ] T009 [P] [US2] Extend `ChatMessage`, `SessionMessage` (`@JsonInclude(NON_EMPTY)`, preserving 5/6-arg ctors), `Session` (`appendUserMessage(content, images)` + `ToolResult` attachment preservation), `AgentService`, `ToolResult`, and `ModelCapability` (`boolean supportsVision` + `override(...)`, preserving 6/7-arg ctors) in `qualityos-core/src/main/java/com/qualityos/core/`
- [ ] T010 [US2] Update `TokenEstimator` (`default int estimateImageTokens(String detailLevel)` implemented in `CalibratingTokenEstimator`: `low=85`, `auto=512`, `high=1024`) and `PromptBuilder` to include retained image tokens in `mandatory`, `totalInput`, AND EMA `raw`, apply `retainRecentImageTurns`, emit paired visual observation inside the same `HistoryUnit` for tool screenshots, and degrade older `ImagePart`s before dropping `HistoryUnit`s (`BudgetExceededException` if mandatory + current images exceed window) in `qualityos-core/src/main/java/com/qualityos/core/prompt/`
- [ ] T011 [US2] Enforce `supportsVision` upfront inside `SpringAiProviderServiceImpl.requireCapability(...)` (throwing 4-arg `ModelCapabilityViolationException(ref.name(), ref.model(), "VISION_NOT_SUPPORTED", ...)` before both `chat` and `chatStream`, guaranteeing 0 upstream calls and HTTP 400) in `qualityos-provider/src/main/java/com/qualityos/provider/SpringAiProviderServiceImpl.java`
- [ ] T012 [US2] Update `ProvidersProperties.ModelConfig`, `ConfiguredModelCapabilityRegistry` (`supportsVision=true` on vision models), `ProviderConfiguration` (inject `ObjectProvider<MediaStore>`), `SpringAiMessageMapper` (build `org.springframework.ai.content.Media` on demand from `MediaStore`), AND `SpringAiProviderServiceImpl.appendWireMessage(...)` (serialize OpenAI streaming `image_url` data URI content array) in `qualityos-provider/` and `qualityos-boot/`
- [ ] T013 [P] [US2] Implement `TC-Q04-01` (vision gate 0 upstream calls), `TC-Q04-02` (valid PNG round-trip asserting BOTH `SpringAiMessageMapper` sync AND OpenAI streaming `appendWireMessage` `image_url` + raw SQLite `sessions.messages_json` contains `mediaId` and zero Base64), and `TC-Q04-05` (budget degradation & overflow) in `qualityos-boot/src/test/java/com/qualityos/boot/media/MultimodalVisionRuntimeTest.java`

---

## Phase 4: User Story 3 - MCP Screenshot Loop, CLI `--image` & Vue Console (Priority: P2)

**Goal**: MCP `ImageContent` feeds next ReAct vision turn; CLI accepts `--image`; Vue console supports safe image upload and thumbnail preview.
**Independent Test**: `TC-Q04-03` and `TC-Q04-06` pass; Vue builds cleanly with 0 `v-html`.

- [ ] T014 [US3] Wire optional `MediaStore` + `MediaSecurityValidator` via `ToolConfiguration` -> `McpClientService` -> `McpToolAdapter`; in `McpToolAdapter`, pre-check Base64 length (anti-OOM), decode & validate `McpSchema.ImageContent`, persist via `MediaStore`, emit lightweight `[image attachment: ...]` placeholder text (NEVER `String.valueOf(ImageContent)`), attach `MediaAttachment` to `ToolResult`, and preserve onto `SessionMessage.tool(...)` in `ReActLoop` in `qualityos-tool/src/main/java/com/qualityos/tool/mcp/` and `qualityos-core/src/main/java/com/qualityos/core/react/ReActLoop.java`
- [ ] T015 [US3] Extend `StartRunRequest` (`/sessions/{id}/runs/stream`, `/agents/{name}/session/runs/stream`), `SendMessageRequest` (`/sessions/{id}/messages`), sync `POST /api/v1/runs` (from Q03), and `MessageView` (`attachments`) with `mediaIds[]` validation (`ProjectScopeRequestSupport.reconcile`, count, project & session ownership); add repeatable `--image <path>` Stage-A validation (mutually exclusive with `--resume`, exit 2 on invalid/oversized/bad Magic Bytes; preserve 13-arg `SingleRunRequest` ctor) to `RunCommand` in `qualityos-web/src/main/java/com/qualityos/web/api/` and `qualityos-cli/src/main/java/com/qualityos/cli/command/RunCommand.java`
- [ ] T016 [P] [US3] Add `src/api/media.ts` (importing `scopeHeaders()` & `bearerToken()` from `./client`) and update `SessionsPage.vue` for drag/paste screenshot upload, history thumbnail rendering, and `URL.createObjectURL` cleanup on `onUnmounted` AND session switch (ZERO `v-html`), then run `npm ci && npm run build` in `qualityos-web/src/main/frontend/`
- [ ] T017 [P] [US3] Implement `TC-Q04-03` (real `McpToolAdapter` + `LocalManagedMediaStore` + `ToolExecutor` + `ReActLoop`: `media_attachments` row created, `tool_invocations.result_json` has zero Base64, next ReAct vision turn receives screenshot) in `qualityos-boot/src/test/java/com/qualityos/boot/media/McpScreenshotLoopTest.java`
- [ ] T018 [P] [US3] Implement `TC-Q04-06` (CLI `--image` valid + Stage-A exit 2 invalid/mutually-exclusive + 019/020 plain-text regression) in `qualityos-cli/src/test/java/com/qualityos/cli/command/RunCommandImageTest.java`

---

## Phase 5: Polish & Harness Sign-off (H1–H5)

- [ ] T019 Verify zero `v-html` in `qualityos-web/src/main/frontend/src`, run `mvn -B spotless:apply && mvn -B clean verify` from repo root
- [ ] T020 Write `specs/069-multimodal-vision-runtime/acceptance-report.md` and check `[x]` for Q04 in `docs/requirements/qualityos/README.md`
