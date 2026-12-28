# Research & Technical Decisions: PRD-Q04 (`069-multimodal-vision-runtime`)

## R-01: Flyway Version Alignment
- **Decision**: Use **V26** (`V26__media_attachments.sql`) per `docs/requirements/qualityos/README.md` (after V24 Q01 and V25 Q02).

## R-02: Zero Base64 in Relational Tables
- **Decision**: Store binary image bytes on disk under `<workspace>/media/<projectId>/<env>/<mediaId>.<ext>` using canonical path verification, and store only lightweight `ImagePart(mediaId, mimeType, detailLevel, altText, sizeBytes, sha256)` in `sessions.messages_json` and `tool_invocations.result_json`.
- **Rationale**: Keeps SQLite WAL and session reads fast and prevents multi-megabyte JSON deserialization spikes.

## R-03: Magic Bytes Detection (Zero Extra Library Required)
- **Decision**: Inspect the first 12 bytes of the stream directly in `MediaSecurityValidator`:
  - PNG: `89 50 4E 47 0D 0A 1A 0A`
  - JPEG: `FF D8 FF`
  - WebP: `52 49 46 46` (`RIFF`) at bytes 0–3 AND `57 45 42 50` (`WEBP`) at bytes 8–11
- **Rationale**: Zero external dependency, zero CVE exposure, 100% immune to spoofed filename extensions or fake `Content-Type` headers.

## R-04: MCP `ImageContent` Handoff to Vision Turn (Anti-OOM + Atomic `HistoryUnit`)
- **Decision**: When `McpToolAdapter` receives `McpSchema.ImageContent` (`data()`, `mimeType()`), it pre-checks Base64 string length `<= ((maxBytes + 2) / 3) * 4 + 16` before decoding (note `McpClientService.MAX_RESPONSE_BYTES` is 8 MiB, fitting one 5 MiB PNG), validates Magic Bytes via `MediaSecurityValidator`, saves via `MediaStore` scoped to `ProjectContextHolder.current()`, emits lightweight placeholder text `[image attachment: mediaId=..., mime=..., bytes=...]` (NEVER `String.valueOf(imageContent)`), and attaches `MediaAttachment` to `ToolResult` -> `SessionMessage.tool(...)`. In `PromptBuilder.assembleMessages(...)`, emit a paired multimodal `USER` observation immediately after the `TOOL_RESULT` batch inside the **same `HistoryUnit`** so compaction never splits `ASSISTANT(toolCalls) + TOOL_RESULT + visual observation`.
- **Rationale**: Most OpenAI-compatible tool-role messages accept text only; pairing the screenshot inside the same `HistoryUnit` works across OpenAI (sync + streaming), DashScope, and Gemini while preventing Base64 leaks and orphaned tool calls.

## R-05: Image Token Estimation, EMA Calibration & History Degradation
- **Decision**: Default image token budgets in `TokenEstimator` (`CalibratingTokenEstimator`): `low = 85`, `auto = 512`, `high = 1024` (configurable via `qualityos.media.tokens.*`). Include retained image tokens in `mandatory` (current-turn images), `totalInput` (overflow gate), AND `raw` prompt token calculation (so EMA calibration stays accurate). During `PromptBuilder` compaction: (1) turns older than `retainRecentImageTurns` degrade `ImagePart` -> `TextPart("[image omitted: mediaId=...]")`; (2) under remaining budget pressure, degrade older retained turns' images before dropping whole `HistoryUnit`s; (3) if mandatory text + current images + reserved output > window, throw `BudgetExceededException(CONTEXT_BUDGET_EXCEEDED)` with 0 provider calls.
