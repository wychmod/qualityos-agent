package com.qualityos.core.profile;

/**
 * Agent 运行模式（PRD-Q02）：区分确定性测开模式与普通通用对话模式。
 *
 * <ul>
 *   <li>{@link #QA}：测试/质量保障模式。默认禁用隐式长期记忆召回、禁用记忆写/查工具、禁用终态自动记忆候选提取，确保回归与排障结果可复现、零隐式状态污染。
 *   <li>{@link #GENERAL}：普通通用助手模式（向后兼容缺省值），完整保留既有 Markdown / SQLite 记忆与对话体验。
 * </ul>
 */
public enum AgentMode {
  QA,
  GENERAL;

  private static final String VALUE_QA = "qa";
  private static final String VALUE_GENERAL = "general";
  private static final char ASCII_UPPER_A = 'A';
  private static final char ASCII_UPPER_Z = 'Z';
  private static final int ASCII_CASE_OFFSET = 'a' - 'A';

  /**
   * 按 ASCII 大小写无关解析模式值；null 或空白按向后兼容返回 {@link #GENERAL}，其余非法值直接 fail-fast 抛出 {@link
   * IllegalArgumentException}。
   */
  public static AgentMode parse(String raw) {
    if (raw == null || raw.isBlank()) {
      return GENERAL;
    }
    String normalized = asciiLower(raw.trim());
    if (VALUE_QA.equals(normalized)) {
      return QA;
    }
    if (VALUE_GENERAL.equals(normalized)) {
      return GENERAL;
    }
    throw new IllegalArgumentException(
        "非法 Agent mode：" + raw.replaceAll("[\r\n]", "_") + "（仅支持 qa 或 general）");
  }

  private static String asciiLower(String value) {
    char[] chars = value.toCharArray();
    for (int i = 0; i < chars.length; i++) {
      char c = chars[i];
      if (c >= ASCII_UPPER_A && c <= ASCII_UPPER_Z) {
        chars[i] = (char) (c + ASCII_CASE_OFFSET);
      }
    }
    return new String(chars);
  }
}
