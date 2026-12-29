package com.qualityos.core.artifact;

/**
 * 产物的保留模式（PRD-Q05 / FR-005）。
 *
 * <p>{@link #TEMPORARY} 是 034 的既有语义：过了 TTL、没有有效引用、来源运行已终态，就可以被清理。 {@link #PERMANENT}
 * 是本期新增：测试证据（截图、Playwright trace、JUnit / Allure 报告、日志、diff 报告）必须长期可查， <b>无论多老</b>都不能进入 034
 * 的清理候选，也不能被显式清理批次删除。
 *
 * <p>为什么不复用「无限延长的 {@code retain_until}」：那是单件级的时间点，靠「把日期设到 100 年后」实现永久保护会让
 * 「到期」与「永不清理」在数据上看不出区别，管理员既无法审计也无法一次性列出全部受保护证据。单独一列是显式契约。
 */
public enum ArtifactRetentionMode {

  /** 到期可清理（034 既有语义）。 */
  TEMPORARY,

  /** 永久保留，任何清理路径都不得删除。 */
  PERMANENT;

  /** 宽松解析：未知 / 空值一律按 {@link #TEMPORARY}（历史行与缺列默认）。 */
  public static ArtifactRetentionMode parse(String value) {
    if (value == null || value.isBlank()) {
      return TEMPORARY;
    }
    String trimmed = value.trim();
    for (ArtifactRetentionMode mode : values()) {
      if (mode.name().equals(trimmed)) {
        return mode;
      }
    }
    return TEMPORARY;
  }
}
