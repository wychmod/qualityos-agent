# Tasks: Multimodal Messages & Vision Attachments Runtime (PRD-Q04)

**Input**: Design documents from `specs/069-multimodal-vision-runtime/`
**Prerequisites**: `plan.md`, `spec.md`, `research.md`, `data-model.md`, `contracts/multimodal-media-api.md`

## Mandatory Execution Guardrails
- Never persist raw Base64 image bytes into `sessions.messages_json` or `tool_invocations.result_json`.
- Perform streaming SHA-256 and disk writes OUTSIDE `@Transactional` DB transactions; no `synchronized` around file I/O.
- Zero `v-html` in Vue frontend; run `npm ci && npm run build` in `qualityos-web/src/main/frontend`.
- Run `mvn -B spotless:apply && mvn -B clean verify` from repo root.

---

## Phase 1: Foundational Media Domain & V26 Storage

- [ ] T001 [P] Create `ContentPart` (sealed), `TextPart`, `ImagePart`, `MediaAttachment`, `MediaValidationException`, and `MediaStore` SPI in `qualityos-core/src/main/java/com/qualityos/core/media/`
- [ ] T002 [P] Create `MediaSecurityValidator` checking Magic Bytes (PNG/JPEG/WebP), MIME allowlist, `maxBytes` (default 5 MiB), and `maxImagesPerRequest` (default 8) in `qualityos-core/src/main/java/com/qualityos/core/media/MediaSecurityValidator.java`
- [ ] T003 Create dual-track Flyway migrations in `qualityos-storage/src/main/resources/db/migration/sqlite/V26__media_attachments.sql` and `qualityos-storage/src/main/resources/db/migration/postgresql/V26__media_attachments.sql`
- [ ] T004 Implement `MediaAttachmentEntity`, `MediaAttachmentRepository`, and `LocalManagedMediaStore` (canonical path containment, streaming SHA-256 and atomic disk write outside DB tx) in `qualityos-storage/src/main/java/com/qualityos/storage/media/`
- [ ] T005 [P] Add V26 migration and `LocalManagedMediaStore` unit/storage test in `qualityos-storage/src/test/java/com/qualityos/storage/media/LocalManagedMediaStoreTest.java`

---

## Phase 2: User Story 1 - Managed Media API & Security Validation (Priority: P1) 🎯 MVP

**Goal**: Secure `POST /api/v1/media` & `GET /api/v1/media/{mediaId}` rejecting spoofed/oversized/cross-project requests.
**Independent Test**: `TC-Q04-04` passes.

- [ ] T006 [US1] Create `MediaApiController` (`POST /api/v1/media`, `GET /api/v1/media/{mediaId}` with `X-Content-Type-Options: nosniff`, `Cache-Control: no-store`, and strict `(projectId, env)` & principal authorization) and map `MediaValidationException` -> `400` in `GlobalExceptionHandler` in `qualityos-web/src/main/java/com/qualityos/web/`
- [ ] T007 [US1] Add `qualityos.media.*` properties (`max-bytes`, `max-images-per-request`, `retain-recent-image-turns`, `tokens.*`) in `qualityos-boot/src/main/resources/application.yaml` and wire `MediaStore` bean in `qualityos-boot`
- [ ] T008 [P] [US1] Implement `TC-Q04-04` security test (spoofed PNG script -> 400, oversized -> 400, >8 images -> 400, cross-project GET -> 403) in `qualityos-web/src/test/java/com/qualityos/web/api/MediaApiSecurityTest.java`

---

## Phase 3: User Story 2 - Vision Capability Gate, Provider Mapping & Budgeting (Priority: P1)

**Goal**: Non-vision models rejected with 0 upstream calls; vision models receive `Media` parts while DB stores only `mediaId`; older turn images degrade cleanly under budget pressure.
**Independent Test**: `TC-Q04-01`, `TC-Q04-02`, `TC-Q04-05` pass.

- [ ] T009 [P] [US2] Extend `ChatMessage` with optional `List<ContentPart> parts` (keeping full plain-text backward compatibility), `ToolResult` with optional `List<MediaAttachment> attachments`, and `ModelCapability` with `boolean supportsVision` in `qualityos-core/src/main/java/com/qualityos/core/`
- [ ] T010 [US2] Update `TokenEstimator` (`low=85`, `auto=512`, `high=1024`) and `PromptBuilder` to count image tokens and degrade older turn `ImagePart`s into text placeholders without splitting `HistoryUnit`s (throwing `CONTEXT_BUDGET_EXCEEDED` if required + current images exceed window) in `qualityos-core/src/main/java/com/qualityos/core/prompt/`
- [ ] T011 [US2] Enforce `supportsVision` gate in `ReActLoop` (throwing `ModelCapabilityViolationException(VISION_NOT_SUPPORTED)` with 0 provider calls when `ImagePart` present and `!supportsVision`) in `qualityos-core/src/main/java/com/qualityos/core/react/ReActLoop.java`
- [ ] T012 [US2] Update `BuiltinModelCapabilities` (`supportsVision=true` on vision models) and `SpringAiMessageMapper` to load bytes from `MediaStore` on demand and build Spring AI multimodal `Media` messages in `qualityos-provider/src/main/java/com/qualityos/provider/`
- [ ] T013 [P] [US2] Implement `TC-Q04-01` (vision gate 0 upstream calls), `TC-Q04-02` (valid PNG round-trip + DB contains `mediaId` and zero Base64), and `TC-Q04-05` (budget degradation & overflow) in `qualityos-boot/src/test/java/com/qualityos/boot/media/MultimodalVisionRuntimeTest.java`

---

## Phase 4: User Story 3 - MCP Screenshot Loop, CLI `--image` & Vue Console (Priority: P2)

**Goal**: MCP `ImageContent` feeds next ReAct vision turn; CLI accepts `--image`; Vue console supports safe image upload and thumbnail preview.
**Independent Test**: `TC-Q04-03` and `TC-Q04-06` pass; Vue builds cleanly with 0 `v-html`.

- [ ] T014 [US3] Update `McpToolAdapter` to decode MCP `ImageContent`, validate via `MediaSecurityValidator`, persist via `MediaStore`, attach `MediaAttachment` to `ToolResult`, and wire `ReActLoop` to deliver tool screenshots to the next vision iteration in `qualityos-tool/src/main/java/com/qualityos/tool/mcp/McpToolAdapter.java` and `qualityos-core/src/main/java/com/qualityos/core/react/ReActLoop.java`
- [ ] T015 [US3] Update `RunApiController` & `SessionApiController` to accept `mediaIds[]` (enforcing count & project ownership) and add repeatable `--image <path>` option to `RunCommand` in `qualityos-web/src/main/java/com/qualityos/web/api/` and `qualityos-cli/src/main/java/com/qualityos/cli/command/RunCommand.java`
- [ ] T016 [P] [US3] Add `src/api/media.ts` and update `SessionsPage.vue` for drag/paste screenshot upload and authenticated blob `<img>` preview (ZERO `v-html`), then run `npm ci && npm run build` in `qualityos-web/src/main/frontend/`
- [ ] T017 [P] [US3] Implement `TC-Q04-03` (MCP `ImageContent` screenshot -> `media_attachments` -> next ReAct vision turn) in `qualityos-boot/src/test/java/com/qualityos/boot/media/McpScreenshotLoopTest.java`
- [ ] T018 [P] [US3] Implement `TC-Q04-06` (CLI `--image` + 019/020 plain-text regression) in `qualityos-cli/src/test/java/com/qualityos/cli/command/RunCommandImageTest.java`

---

## Phase 5: Polish & Harness Sign-off (H1–H5)

- [ ] T019 Verify zero `v-html` in `qualityos-web/src/main/frontend/src`, run `mvn -B spotless:apply && mvn -B clean verify` from repo root
- [ ] T020 Write `specs/069-multimodal-vision-runtime/acceptance-report.md` and check `[x]` for Q04 in `docs/requirements/qualityos/README.md`
