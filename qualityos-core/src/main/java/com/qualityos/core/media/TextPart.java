package com.qualityos.core.media;

/**
 * 文本内容块（PRD-Q04）。
 *
 * @param text 正文；{@code null} 归一为空串
 */
public record TextPart(String text) implements ContentPart {

  public TextPart {
    text = text == null ? "" : text;
  }

  /** 便捷工厂。 */
  public static TextPart of(String text) {
    return new TextPart(text);
  }
}
