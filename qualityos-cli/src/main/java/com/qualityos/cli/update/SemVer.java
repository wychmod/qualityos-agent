package com.qualityos.cli.update;

import java.util.regex.Pattern;

/** 轻量语义化版本号解析与比较器（支持可选 {@code v} 前缀与预发布标签，无 ReDoS 回溯风险，拒绝路径穿越字符）。 */
public final class SemVer implements Comparable<SemVer> {

  private static final Pattern SAFE_TOKEN = Pattern.compile("^[a-zA-Z0-9._-]+$");
  private static final String PARENT_SEGMENT = "..";
  private static final String PREFIX_V_LOWER = "v";
  private static final String PREFIX_V_UPPER = "V";
  private static final int EXPECTED_PARTS = 3;

  private final int major;
  private final int minor;
  private final int patch;
  private final String preRelease;
  private final String normalized;

  private SemVer(int major, int minor, int patch, String preRelease) {
    this.major = major;
    this.minor = minor;
    this.patch = patch;
    this.preRelease = preRelease == null ? "" : preRelease;
    this.normalized =
        this.preRelease.isEmpty()
            ? major + "." + minor + "." + patch
            : major + "." + minor + "." + patch + "-" + this.preRelease;
  }

  /** ASCII 字符转小写（避免非 ASCII 区域大小写映射告警）。 */
  public static String asciiLower(String raw) {
    if (raw == null || raw.isEmpty()) {
      return "";
    }
    StringBuilder sb = new StringBuilder(raw.length());
    for (int i = 0; i < raw.length(); i++) {
      char ch = raw.charAt(i);
      if (ch >= 'A' && ch <= 'Z') {
        sb.append((char) (ch + ('a' - 'A')));
      } else {
        sb.append(ch);
      }
    }
    return sb.toString();
  }

  /** 校验版本字符串是否安全（防路径穿越），并返回去除前导 {@code v} 的规范文本。 */
  public static String requireSafeVersionToken(String raw) {
    if (raw == null || raw.isBlank()) {
      throw new IllegalArgumentException("版本号不能为空");
    }
    String trimmed = raw.trim();
    if (PARENT_SEGMENT.equals(trimmed)
        || ".".equals(trimmed)
        || trimmed.contains(PARENT_SEGMENT)
        || !SAFE_TOKEN.matcher(trimmed).matches()) {
      throw new IllegalArgumentException("非法版本号标识: " + trimmed);
    }
    return stripVersionPrefix(trimmed);
  }

  private static String stripVersionPrefix(String value) {
    if (value.startsWith(PREFIX_V_LOWER) || value.startsWith(PREFIX_V_UPPER)) {
      return value.substring(1);
    }
    return value;
  }

  /** 解析标准语义化版本；非标准开发版本（如 {@code dev}）返回 {@code null}。 */
  public static SemVer parseOrNull(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    String s = stripVersionPrefix(raw.trim());
    int dash = s.indexOf('-');
    String core = dash >= 0 ? s.substring(0, dash) : s;
    String pre = dash >= 0 ? s.substring(dash + 1) : "";
    if (dash >= 0 && !isValidPreRelease(pre)) {
      return null;
    }
    String[] parts = core.split("\\.", -1);
    if (parts.length != EXPECTED_PARTS) {
      return null;
    }
    Integer maj = parseNonNegativeInt(parts[0]);
    Integer min = parseNonNegativeInt(parts[1]);
    Integer pat = parseNonNegativeInt(parts[2]);
    if (maj == null || min == null || pat == null) {
      return null;
    }
    return new SemVer(maj, min, pat, pre);
  }

  private static boolean isValidPreRelease(String pre) {
    return !pre.isEmpty() && SAFE_TOKEN.matcher(pre).matches();
  }

  private static Integer parseNonNegativeInt(String part) {
    if (part == null || part.isEmpty()) {
      return null;
    }
    for (int i = 0; i < part.length(); i++) {
      char ch = part.charAt(i);
      if (ch < '0' || ch > '9') {
        return null;
      }
    }
    try {
      return Integer.valueOf(part);
    } catch (NumberFormatException ignored) {
      return null;
    }
  }

  /** 判断目标版本是否严格高于当前版本。当前版本为 dev 或无法解析时视为可更新。 */
  public static boolean isNewer(String candidateRaw, String currentRaw) {
    SemVer candidate = parseOrNull(candidateRaw);
    if (candidate == null) {
      return false;
    }
    SemVer current = parseOrNull(currentRaw);
    if (current == null) {
      return true;
    }
    return candidate.compareTo(current) > 0;
  }

  public int major() {
    return major;
  }

  public int minor() {
    return minor;
  }

  public int patch() {
    return patch;
  }

  public String preRelease() {
    return preRelease;
  }

  public String normalized() {
    return normalized;
  }

  @Override
  public int compareTo(SemVer other) {
    int cmp = Integer.compare(this.major, other.major);
    if (cmp != 0) {
      return cmp;
    }
    cmp = Integer.compare(this.minor, other.minor);
    if (cmp != 0) {
      return cmp;
    }
    cmp = Integer.compare(this.patch, other.patch);
    if (cmp != 0) {
      return cmp;
    }
    boolean thisStable = this.preRelease.isEmpty();
    boolean otherStable = other.preRelease.isEmpty();
    if (thisStable && otherStable) {
      return 0;
    }
    if (thisStable) {
      return 1;
    }
    if (otherStable) {
      return -1;
    }
    return asciiLower(this.preRelease).compareTo(asciiLower(other.preRelease));
  }

  @Override
  public boolean equals(Object obj) {
    if (this == obj) {
      return true;
    }
    if (!(obj instanceof SemVer other)) {
      return false;
    }
    return compareTo(other) == 0;
  }

  @Override
  public int hashCode() {
    return asciiLower(normalized).hashCode();
  }

  @Override
  public String toString() {
    return normalized;
  }
}
