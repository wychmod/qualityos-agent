package com.qualityos.core.media;

/**
 * 图片内容块（PRD-Q04 FR-001）：只放受管附件的轻量元数据，<b>不含</b>二进制或 Base64 原文。
 *
 * <p>二进制在组装上游请求时由 provider 模块按 {@code mediaId} 从 {@link MediaStore} 读取，因此 {@code
 * sessions.messages_json} / {@code tool_invocations.result_json} 里永远只有几十字节的引用（FR-004 / SC-002）。
 *
 * <p>构造期只做归一化不做硬校验：这些记录会被历史会话 JSON 反序列化，历史行里的异常值不应让整条会话读不出来； MIME / Magic Bytes / 体积 / 张数上限由 {@link
 * MediaSecurityValidator} 在写入口统一校验。
 *
 * @param mediaId 受管附件标识（{@code ^med_[0-9a-f]{16,32}$}）
 * @param mimeType {@code image/png} / {@code image/jpeg} / {@code image/webp}
 * @param detailLevel 精细化档位 {@code low | auto | high}（缺省 / 非法值归一为 {@code auto}）
 * @param altText 可选替代文本（空串表示未提供）
 * @param sizeBytes 原始字节数
 * @param sha256 原始字节的 SHA-256（64 位小写十六进制）
 */
public record ImagePart(
    String mediaId,
    String mimeType,
    String detailLevel,
    String altText,
    long sizeBytes,
    String sha256)
    implements ContentPart {

  /** 缺省精细化档位。 */
  public static final String DETAIL_AUTO = "auto";

  /** 低精细化。 */
  public static final String DETAIL_LOW = "low";

  /** 高精细化。 */
  public static final String DETAIL_HIGH = "high";

  public ImagePart {
    mediaId = mediaId == null ? "" : mediaId.trim();
    mimeType = mimeType == null ? "" : mimeType.trim();
    detailLevel = normalizeDetail(detailLevel);
    altText = altText == null ? "" : altText;
    sha256 = sha256 == null ? "" : sha256.trim();
  }

  /** 三参便捷构造：未指定精细化与替代文本。 */
  public ImagePart(String mediaId, String mimeType, long sizeBytes) {
    this(mediaId, mimeType, DETAIL_AUTO, "", sizeBytes, "");
  }

  /**
   * 归一精细化档位：只接受 {@code low} / {@code auto} / {@code high}，其余（含 null、空白、大小写变体）落回 {@code auto}。
   *
   * <p>刻意不用 {@code toLowerCase(Locale.ROOT)}：本仓库的 ASCII 转换一律走 char 循环，避免 Locale 依赖（AGENTS §5）。这里只需
   * 兼容 ASCII 大小写，逐字符折叠即可。
   */
  public static String normalizeDetail(String raw) {
    if (raw == null) {
      return DETAIL_AUTO;
    }
    String value = raw.trim();
    if (value.isEmpty()) {
      return DETAIL_AUTO;
    }
    StringBuilder folded = new StringBuilder(value.length());
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      folded.append(c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c);
    }
    String normalized = folded.toString();
    return switch (normalized) {
      case DETAIL_LOW, DETAIL_AUTO, DETAIL_HIGH -> normalized;
      default -> DETAIL_AUTO;
    };
  }

  @Override
  public String text() {
    return "[image: " + mediaId + "]";
  }
}
