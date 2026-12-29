package com.qualityos.core.provider;

import java.util.Objects;

/**
 * 某个模型实际可用的能力（020 FR-004），供 018 流式、019 预算、020 前置校验、031 诊断与 068 结构化输出共享。
 *
 * @param contextWindowTokens 上下文窗口上限（&gt; 0）
 * @param maxOutputTokens 最大输出（&gt; 0 且 &lt; 窗口）
 * @param supportsStreamingText 是否支持真实正文增量
 * @param supportsNativeToolCalling 是否支持原生结构化工具往返
 * @param supportsCacheUsage 上游协议是否可能回传缓存用量
 * @param source 能力来源
 * @param supportsStructuredOutput 068：上游是否支持原生 {@code response_format: json_schema}
 * @param supportsVision PRD-Q04：上游是否接受多模态图片输入（{@code false} 时含图请求在调用前 400）
 */
public record ModelCapability(
    int contextWindowTokens,
    int maxOutputTokens,
    boolean supportsStreamingText,
    boolean supportsNativeToolCalling,
    boolean supportsCacheUsage,
    CapabilitySource source,
    boolean supportsStructuredOutput,
    boolean supportsVision) {

  /** 能力来源。 */
  public enum CapabilitySource {
    CONFIGURED,
    BUILTIN_DEFAULT,
    CONSERVATIVE_FALLBACK
  }

  public ModelCapability {
    if (contextWindowTokens <= 0) {
      throw new IllegalArgumentException("contextWindowTokens 必须大于 0");
    }
    if (maxOutputTokens <= 0 || maxOutputTokens >= contextWindowTokens) {
      throw new IllegalArgumentException("maxOutputTokens 必须大于 0 且小于 contextWindowTokens");
    }
    Objects.requireNonNull(source, "source 不能为空");
  }

  /**
   * 020 既有 6 参兼容构造：未声明原生结构化输出、未声明视觉能力（两者均保守为 {@code false}）。
   *
   * <p>保持它存在是硬约束：020/031 的单测与轻量装配都按这 6 个参数构造，新增字段不得让它们改调用点。
   */
  public ModelCapability(
      int contextWindowTokens,
      int maxOutputTokens,
      boolean supportsStreamingText,
      boolean supportsNativeToolCalling,
      boolean supportsCacheUsage,
      CapabilitySource source) {
    this(
        contextWindowTokens,
        maxOutputTokens,
        supportsStreamingText,
        supportsNativeToolCalling,
        supportsCacheUsage,
        source,
        false,
        false);
  }

  /** 068 的 7 参兼容构造：声明了结构化输出，但未声明视觉能力。 */
  public ModelCapability(
      int contextWindowTokens,
      int maxOutputTokens,
      boolean supportsStreamingText,
      boolean supportsNativeToolCalling,
      boolean supportsCacheUsage,
      CapabilitySource source,
      boolean supportsStructuredOutput) {
    this(
        contextWindowTokens,
        maxOutputTokens,
        supportsStreamingText,
        supportsNativeToolCalling,
        supportsCacheUsage,
        source,
        supportsStructuredOutput,
        false);
  }

  /**
   * 020 既有 5 参 {@code override(...)} 兼容：不改变 {@code supportsStructuredOutput} 与 {@code
   * supportsVision}。
   *
   * <p>保守语义：配置里没提到某一能力时，沿用基线的判断（内置基线按模型族声明，见 {@code BuiltinModelCapabilities}）。
   */
  public ModelCapability override(
      Integer window, Integer maxOutput, Boolean streaming, Boolean nativeTools, Boolean cache) {
    return override(window, maxOutput, streaming, nativeTools, cache, null, null);
  }

  /** 068 完整覆写：显式给出 {@code supportsStructuredOutput} 时以它为准，给 null 时沿用当前值。 */
  public ModelCapability override(
      Integer window,
      Integer maxOutput,
      Boolean streaming,
      Boolean nativeTools,
      Boolean cache,
      Boolean structuredOutput) {
    return override(window, maxOutput, streaming, nativeTools, cache, structuredOutput, null);
  }

  /** PRD-Q04 完整覆写：在 068 六参覆写之上再给出 {@code supportsVision}，给 null 时沿用当前值。 */
  public ModelCapability override(
      Integer window,
      Integer maxOutput,
      Boolean streaming,
      Boolean nativeTools,
      Boolean cache,
      Boolean structuredOutput,
      Boolean vision) {
    return new ModelCapability(
        window == null ? contextWindowTokens : window,
        maxOutput == null ? maxOutputTokens : maxOutput,
        streaming == null ? supportsStreamingText : streaming,
        nativeTools == null ? supportsNativeToolCalling : nativeTools,
        cache == null ? supportsCacheUsage : cache,
        CapabilitySource.CONFIGURED,
        structuredOutput == null ? supportsStructuredOutput : structuredOutput.booleanValue(),
        vision == null ? supportsVision : vision.booleanValue());
  }

  /** 068：返回仅替换原生结构化输出标志的副本（来源不变，供装配层按模型族标注）。 */
  public ModelCapability withStructuredOutput(boolean supported) {
    return new ModelCapability(
        contextWindowTokens,
        maxOutputTokens,
        supportsStreamingText,
        supportsNativeToolCalling,
        supportsCacheUsage,
        source,
        supported,
        supportsVision);
  }

  /** PRD-Q04：返回仅替换视觉能力标志的副本（来源不变，供装配层按模型族标注）。 */
  public ModelCapability withVision(boolean supported) {
    return new ModelCapability(
        contextWindowTokens,
        maxOutputTokens,
        supportsStreamingText,
        supportsNativeToolCalling,
        supportsCacheUsage,
        source,
        supportsStructuredOutput,
        supported);
  }
}
