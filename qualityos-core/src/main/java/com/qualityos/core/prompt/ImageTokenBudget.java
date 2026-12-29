package com.qualityos.core.prompt;

import com.qualityos.core.media.ContentPart;
import com.qualityos.core.media.ImagePart;
import java.util.List;

/**
 * 图片 token 估算基线（PRD-Q04 FR-005 / research R-05）。
 *
 * <p>按 {@code detailLevel} 给出每张图的等效 token：{@code low=85}、{@code auto=512}、{@code high=1024}，可经
 * {@code qualityos.media.tokens.*} 覆盖。{@link PromptBuilder} 用它把「保留的原图」计入 {@code mandatory}、{@code
 * totalInput} 与 EMA 校准 {@code raw}，否则带图会话会在预算判定时系统性低估、直到上游 {@code context_length_exceeded} 才暴露。
 *
 * <p>不可变、线程安全。
 *
 * @param low 低精细化每图 token（{@code >= 1}）
 * @param auto 自动每图 token（{@code >= 1}）
 * @param high 高精细化每图 token（{@code >= 1}）
 */
public record ImageTokenBudget(int low, int auto, int high) {

  /** 契约默认值。 */
  public static final ImageTokenBudget DEFAULT = new ImageTokenBudget(85, 512, 1024);

  public ImageTokenBudget {
    if (low <= 0 || auto <= 0 || high <= 0) {
      throw new IllegalArgumentException("图片 token 基线必须全部大于 0");
    }
  }

  /** 按 {@code detailLevel} 取基线；未知档位（含 null）按 {@code auto}。 */
  public int tokensFor(String detailLevel) {
    if (detailLevel == null) {
      return auto;
    }
    return switch (detailLevel.trim()) {
      case ImagePart.DETAIL_LOW -> low;
      case ImagePart.DETAIL_HIGH -> high;
      default -> auto;
    };
  }

  /** 单张图片块的估算 token。 */
  public int tokensFor(ImagePart part) {
    return part == null ? 0 : tokensFor(part.detailLevel());
  }

  /** 一组内容块里图片部分的总估算 token（文本块不计入，由文本估算器负责）。 */
  public int tokensForParts(List<ContentPart> parts) {
    if (parts == null || parts.isEmpty()) {
      return 0;
    }
    int total = 0;
    for (ContentPart part : parts) {
      if (part instanceof ImagePart image) {
        total += tokensFor(image);
      }
    }
    return total;
  }
}
