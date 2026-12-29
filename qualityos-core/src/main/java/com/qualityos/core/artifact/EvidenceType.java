package com.qualityos.core.artifact;

/**
 * 测试证据类型（PRD-Q05 / FR-006，契约 §4）。
 *
 * <p>枚举值就是对外协议：{@code POST /api/v1/evidences} 的 {@code evidenceType} 只接受这六个名字（大小写不敏感， 按 ASCII
 * 逐字符归一），未知值一律 400——让「自创类型」在入库前就被挡住，而不是在报表端才暴露成脏数据。
 */
public enum EvidenceType {

  /** 失败截图。 */
  SCREENSHOT("image/png"),

  /** Playwright trace 压缩包。 */
  PLAYWRIGHT_TRACE("application/zip"),

  /** JUnit XML 报告。 */
  JUNIT_XML("application/xml"),

  /** Allure 结果压缩包。 */
  ALLURE_ZIP("application/zip"),

  /** 运行日志打包。 */
  LOG_BUNDLE("application/gzip"),

  /** 截图 / 像素 diff 报告。 */
  DIFF_REPORT("application/json");

  private final String defaultMimeType;

  EvidenceType(String defaultMimeType) {
    this.defaultMimeType = defaultMimeType;
  }

  /** 该类型缺省 MIME（上传未带 {@code Content-Type} 时兜底）。 */
  public String defaultMimeType() {
    return defaultMimeType;
  }

  /** 宽松解析：未知值返回 {@code null}，由调用方决定 400。 */
  public static EvidenceType parse(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    String normalized = asciiLower(value.trim());
    for (EvidenceType type : values()) {
      if (asciiLower(type.name()).equals(normalized)) {
        return type;
      }
    }
    return null;
  }

  /** 逐字符 ASCII 小写（理由见 {@link ArtifactCategory#parse(String)}）。 */
  private static String asciiLower(String value) {
    StringBuilder lowered = new StringBuilder(value.length());
    for (int i = 0; i < value.length(); i++) {
      char current = value.charAt(i);
      lowered.append(current >= 'A' && current <= 'Z' ? (char) (current + ('a' - 'A')) : current);
    }
    return lowered.toString();
  }
}
