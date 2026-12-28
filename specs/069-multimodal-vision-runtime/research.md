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

## R-04: MCP `ImageContent` Handoff to Vision Turn
- **Decision**: When `McpToolAdapter` receives `ImageContent` from an MCP tool result, it Base64-decodes with bounded size check (`<= maxBytes`), validates Magic Bytes via `MediaSecurityValidator`, saves via `MediaStore` scoped to current `ProjectContext`, attaches `MediaAttachment` to `ToolResult`, and `ReActLoop` includes a lightweight multimodal follow-up user/tool-observation visual part on the next provider call (gated by `supportsVision`).
- **Rationale**: Most OpenAI-compatible tool-role messages accept text only; attaching the screenshot in a paired visual observation block (or provider-supported multimodal tool content) works reliably across OpenAI, DashScope, and Gemini vision endpoints.

## R-05: Image Token Estimation & History Degradation
- **Decision**: Default image token budgets in `TokenEstimator`: `low = 85`, `auto = 512`, `high = 1024` (configurable via `qualityos.media.tokens.*`). During `PromptBuilder` history compaction, older turns' `ImagePart`s are replaced with `TextPart("[image omitted: mediaId=" + mediaId + "]")` while preserving atomic `HistoryUnit` boundaries and retaining the current turn's original `ImagePart`s.
- **Rationale**: Mirrors OpenAI/vision pricing heuristics and integrates cleanly with existing 019 budget compaction.
