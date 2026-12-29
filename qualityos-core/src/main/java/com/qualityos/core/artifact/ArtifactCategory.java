package com.qualityos.core.artifact;

import java.util.List;

/**
 * 受治理的产物类别（034 / 契约 §1；PRD-Q05 追加 {@link #TEST_EVIDENCE}）。
 *
 * <p>每个类别各自绑定一个受管存储根与一条保留期配置；未登记到本枚举的派生物不进入清理范围。
 *
 * <p><b>永久类与临时类必须能一眼分开</b>：034 的清理遍历曾经直接写 {@code ArtifactCategory.values()}，加了 {@code
 * TEST_EVIDENCE} 之后那样写会把「永久证据」也当成清理候选。因此这里同时提供 {@link #isPermanentOnly()} 与 {@link
 * #temporaryCategories()}，让「哪些类会被清理」只有一个答案。
 */
public enum ArtifactCategory {

  /** 019 大工具结果的外置派生缓存。 */
  TOOL_RESULT_CACHE("tool-result-cache", "artifacts/tool-result-cache"),

  /** 025 写前快照（回退用）。 */
  TASK_SNAPSHOT("task-snapshot", "file-change-snapshots"),

  /** 030 试跑临时报告附件。 */
  PREFLIGHT_ARTIFACT("preflight-artifact", "artifacts/preflight"),

  /**
   * PRD-Q05 测试证据（截图 / Playwright trace / JUnit 与 Allure 报告 / 日志 / diff 报告）。
   *
   * <p>受管根与 {@code TOOL_RESULT_CACHE} 同级，但保留模式恒为 {@link ArtifactRetentionMode#PERMANENT}， 永不进入 034
   * 清理候选。
   */
  TEST_EVIDENCE("test-evidence", "artifacts/test-evidence");

  private final String configKey;
  private final String managedRelativeRoot;

  ArtifactCategory(String configKey, String managedRelativeRoot) {
    this.configKey = configKey;
    this.managedRelativeRoot = managedRelativeRoot;
  }

  /** 配置键后缀：{@code qualityos.artifacts.retention.<configKey>}。 */
  public String configKey() {
    return configKey;
  }

  /** 相对工作区根的受管目录（不允许绝对路径，也不允许跳出工作区）。 */
  public String managedRelativeRoot() {
    return managedRelativeRoot;
  }

  /** 该类别是否只能以永久模式存在（清理一律跳过）。 */
  public boolean isPermanentOnly() {
    return this == TEST_EVIDENCE;
  }

  /** 会被 034 清理的类别（顺序与枚举声明一致，便于稳定分页与测试断言）。 */
  public static List<ArtifactCategory> temporaryCategories() {
    List<ArtifactCategory> temporary = new java.util.ArrayList<>(values().length);
    for (ArtifactCategory category : values()) {
      if (!category.isPermanentOnly()) {
        temporary.add(category);
      }
    }
    return List.copyOf(temporary);
  }

  /** 宽松解析：未知值返回 {@code null}，由调用方决定 400。 */
  public static ArtifactCategory parse(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    String normalized = asciiLower(value.trim());
    for (ArtifactCategory category : values()) {
      if (asciiLower(category.name()).equals(normalized) || category.configKey.equals(normalized)) {
        return category;
      }
    }
    return null;
  }

  /**
   * 逐字符 ASCII 小写（不用 {@code toLowerCase} / {@code equalsIgnoreCase}：Unicode 大小写映射会让 {@code
   * "tool-result-cache"} 之外的怪字符被误判为同一值，findsecbugs 也会报 {@code IMPROPER_UNICODE}）。
   */
  private static String asciiLower(String value) {
    StringBuilder lowered = new StringBuilder(value.length());
    for (int i = 0; i < value.length(); i++) {
      char current = value.charAt(i);
      lowered.append(current >= 'A' && current <= 'Z' ? (char) (current + ('a' - 'A')) : current);
    }
    return lowered.toString();
  }
}
