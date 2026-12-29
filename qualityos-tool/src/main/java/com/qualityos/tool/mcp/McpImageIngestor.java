package com.qualityos.tool.mcp;

import com.qualityos.core.media.MediaAttachment;
import com.qualityos.core.media.MediaSecurityValidator;
import com.qualityos.core.media.MediaStore;
import com.qualityos.core.media.MediaValidationException;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.run.RunContext;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * MCP {@code ImageContent} → 受管附件（PRD-Q04 FR-006 / research R-04）。
 *
 * <p>三步：<b>解码前</b>按 Base64 字符串长度预判体积（防 OOM，映射到 {@code (maxBytes + 2) / 3 * 4 + 16} 的上界）→ 解码后校验
 * Magic Bytes / MIME 白名单 → 按当前 {@code ProjectContext} 存入 {@link MediaStore}。
 *
 * <p>输出<b>只</b>是轻量占位文本与元数据：绝不把 {@link McpSchema.ImageContent} 交给 {@code String.valueOf(...)}（那会把
 * Base64 整段写进 {@code tool_invocations.result_json}，直接违反 FR-004）。
 *
 * <p>未装配存储 / 校验器时（轻量上下文）退化为纯占位文本，占用与格式都保持安全默认。
 */
final class McpImageIngestor {

  private static final Logger LOG = LoggerFactory.getLogger(McpImageIngestor.class);

  /** Base64 每 4 个编码字符表示 3 个原始字节。 */
  private static final int BASE64_CHARS_PER_GROUP = 4;

  /** 每个 Base64 编码组的原始字节数。 */
  private static final int BASE64_BYTES_PER_GROUP = 3;

  /** 解码体积预判的宽松余量（吸收填充符与换行）。 */
  private static final int BASE64_DECODE_SLACK_BYTES = 3;

  private final MediaStore mediaStore;
  private final MediaSecurityValidator validator;

  McpImageIngestor(MediaStore mediaStore, MediaSecurityValidator validator) {
    this.mediaStore = mediaStore;
    this.validator = validator;
  }

  /** 是否具备真正的入库能力（决定占位文本是「已登记」还是「未装配存储」）。 */
  boolean canIngest() {
    return mediaStore != null && validator != null;
  }

  /**
   * 摄取一批 MCP 内容块。
   *
   * @param contents MCP 返回的内容块
   * @return 占位文本行与已登记附件（顺序与输入一致）
   */
  IngestResult ingest(List<McpSchema.Content> contents) {
    if (contents == null || contents.isEmpty()) {
      return IngestResult.EMPTY;
    }
    List<String> lines = new ArrayList<>(contents.size());
    List<MediaAttachment> attachments = new ArrayList<>();
    for (McpSchema.Content content : contents) {
      if (content instanceof McpSchema.ImageContent image) {
        lines.add(ingestOne(image, attachments));
      } else if (content instanceof McpSchema.TextContent text) {
        lines.add(text.text());
      } else {
        // 其它内容块（资源引用等）：只写类型名，绝不 toString 出整个载荷。
        lines.add("[unsupported content: " + content.type() + "]");
      }
    }
    return new IngestResult(List.copyOf(lines), List.copyOf(attachments));
  }

  private String ingestOne(McpSchema.ImageContent image, List<MediaAttachment> attachments) {
    String mime = MediaSecurityValidator.normalizeMime(image.mimeType());
    String base64 = image.data();
    if (!canIngest()) {
      return placeholder("not persisted", mime, 0, null, "media store not configured");
    }
    if (!MediaSecurityValidator.isSupportedMime(mime)) {
      return placeholder("rejected", mime, 0, null, "unsupported mime");
    }
    if (base64 == null || base64.isEmpty()) {
      return placeholder("rejected", mime, 0, null, "empty payload");
    }
    // 解码前先判体积：一个 5 MiB 图约 6.7 MiB Base64，直接 decode 一个超大串会先 OOM 再谈"超限"。
    long decodedUpperBound =
        ((long) base64.length() / BASE64_CHARS_PER_GROUP) * BASE64_BYTES_PER_GROUP;
    if (decodedUpperBound > validator.maxBytes() + BASE64_DECODE_SLACK_BYTES) {
      return placeholder("rejected", mime, decodedUpperBound, null, "exceeds max bytes");
    }
    byte[] bytes;
    try {
      bytes = Base64.getDecoder().decode(base64);
    } catch (IllegalArgumentException invalid) {
      return placeholder("rejected", mime, 0, null, "invalid base64");
    }
    if (bytes.length == 0) {
      return placeholder("rejected", mime, 0, null, "empty payload");
    }
    try {
      String validatedMime = validator.validate(mime, bytes);
      ProjectContext scope = ProjectContextHolder.current();
      RunContext run = RunContext.current();
      MediaAttachment attachment =
          mediaStore.save(
              new MediaStore.SaveCommand(
                  bytes,
                  validatedMime,
                  scope.projectId(),
                  scope.env(),
                  sessionIdOf(run),
                  run == null ? null : run.runId(),
                  ownerPrincipalIdOf(run)));
      attachments.add(attachment);
      return placeholder(
          "attached", attachment.mimeType(), attachment.sizeBytes(), attachment, null);
    } catch (MediaValidationException rejected) {
      return placeholder("rejected", mime, bytes.length, null, rejected.reason().name());
    } catch (RuntimeException failure) {
      LOG.warn("MCP 截图入库失败：mime={} reason={}", safe(mime), safe(failure.getMessage()));
      return placeholder("rejected", mime, bytes.length, null, "persist failed");
    }
  }

  /**
   * 生成轻量占位文本（{@code [image attachment: mediaId=..., mime=..., bytes=...]}）。
   *
   * <p>这就是进入 {@code ToolResult.content} 与 {@code tool_invocations.result_json} 的全部图片信息——没有 Base64。
   */
  private static String placeholder(
      String state, String mime, long bytes, MediaAttachment attachment, String reason) {
    StringBuilder line = new StringBuilder("[image ").append(state).append(": ");
    if (attachment != null) {
      line.append("mediaId=").append(attachment.mediaId()).append(", ");
    }
    line.append("mime=").append(safe(mime)).append(", bytes=").append(Math.max(0, bytes));
    if (reason != null) {
      line.append(", reason=").append(safe(reason));
    }
    return line.append(']').toString();
  }

  /** PRD-Q04：从运行上下文绑定归属会话，避免工具截图成为「同项目任何人可下载」的无主附件。 */
  private static String sessionIdOf(RunContext run) {
    if (run == null || run.sessionId() == null || run.sessionId().isBlank()) {
      return null;
    }
    return run.sessionId();
  }

  /**
   * PRD-Q04：从运行上下文绑定属主；运行记录未带属主时回落当前已认证主体。
   *
   * <p>本地无认证模式两者都为空时保持 {@code null}（与无认证工作区口径一致）；enforced 模式下引用解析器会对 无主附件 fail-closed 拒绝。
   */
  private static String ownerPrincipalIdOf(RunContext run) {
    if (run != null && run.ownerPrincipalId() != null && !run.ownerPrincipalId().isBlank()) {
      return run.ownerPrincipalId();
    }
    Principal principal = PrincipalContext.currentOrNull();
    if (principal != null && principal.isAuthenticated()) {
      return principal.id();
    }
    return null;
  }

  private static String safe(String value) {
    if (value == null) {
      return "";
    }
    return value.replaceAll("[\r\n]", "_");
  }

  /** 摄取结果：占位文本行 + 已登记附件。 */
  record IngestResult(List<String> lines, List<MediaAttachment> attachments) {

    static final IngestResult EMPTY = new IngestResult(List.of(), List.of());
  }
}
