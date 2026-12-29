package com.qualityos.provider;

import com.qualityos.core.provider.ModelCapability;
import com.qualityos.core.provider.ModelCapability.CapabilitySource;

/**
 * 内置已知模型能力基线与保守兜底（020 契约 §1.2）。
 *
 * <p>精确匹配优先，其次前缀匹配；所有值都可被 {@code qualityos.providers[*].models.*} 完全覆写。
 */
final class BuiltinModelCapabilities {

  /** 未知模型的保守兜底窗口。 */
  static final int FALLBACK_WINDOW = 8192;

  /** 未知模型的保守兜底输出上限。 */
  static final int FALLBACK_MAX_OUTPUT = 2048;

  private static final String QWEN_LONG_PREFIX = "qwen-long";
  private static final String QWEN_PLUS_PREFIX = "qwen-plus";
  private static final String QWEN_MAX_PREFIX = "qwen-max";
  private static final String QWEN_TURBO_PREFIX = "qwen-turbo";
  private static final String DEEPSEEK_CHAT_PREFIX = "deepseek-chat";
  private static final String DEEPSEEK_REASONER_PREFIX = "deepseek-reasoner";
  private static final String GPT_4O_PREFIX = "gpt-4o";
  private static final String GPT_41_PREFIX = "gpt-4.1";
  private static final String QWEN_VL_PREFIX = "qwen-vl";
  private static final String CLAUDE_VISION_PREFIX = "claude-3";
  private static final String GEMINI_PREFIX = "gemini";

  private static final int MOCK_WINDOW = 32768;
  private static final int MOCK_MAX_OUTPUT = 4096;
  private static final int DEEPSEEK_WINDOW = 65536;
  private static final int DEEPSEEK_MAX_OUTPUT = 8192;
  private static final int GPT4O_WINDOW = 128000;
  private static final int GPT4O_MAX_OUTPUT = 16384;
  private static final int GPT41_WINDOW = 1047576;
  private static final int GPT41_MAX_OUTPUT = 32768;
  private static final int QWEN_WINDOW = 131072;
  private static final int QWEN_MAX_OUTPUT = 8192;
  private static final int QWEN_LONG_WINDOW = 1000000;
  private static final int QWEN_LONG_MAX_OUTPUT = 8192;
  private static final int QWEN_VL_WINDOW = 131072;
  private static final int QWEN_VL_MAX_OUTPUT = 8192;
  private static final int OPENAI_VISION_WINDOW = 200000;
  private static final int OPENAI_VISION_MAX_OUTPUT = 8192;

  private BuiltinModelCapabilities() {}

  /** 保守兜底：未知模型统一按最保守窗口与输出上限处理。 */
  static ModelCapability fallback(String providerType) {
    return new ModelCapability(
        FALLBACK_WINDOW,
        FALLBACK_MAX_OUTPUT,
        ProvidersProperties.TYPE_OPENAI.equals(providerType),
        true,
        false,
        CapabilitySource.CONSERVATIVE_FALLBACK,
        false,
        false);
  }

  /** 内置基线；未命中返回 null。 */
  static ModelCapability builtin(String providerType, String modelName) {
    if (modelName == null || modelName.isBlank()) {
      return null;
    }
    String model = modelName.trim();
    if (ProvidersProperties.TYPE_MOCK.equals(providerType)) {
      // mock 只回确定性文本：不接受图片，能力门禁因此对 mock 同样生效（TC-Q04-01 用 mock-m 证明 0 次上游调用）。
      return new ModelCapability(
          MOCK_WINDOW, MOCK_MAX_OUTPUT, false, true, false, CapabilitySource.BUILTIN_DEFAULT);
    }
    if (ProvidersProperties.TYPE_DASHSCOPE.equals(providerType)) {
      if (model.startsWith(QWEN_LONG_PREFIX)) {
        return capability(QWEN_LONG_WINDOW, QWEN_LONG_MAX_OUTPUT, true, true, true, false);
      }
      if (model.startsWith(QWEN_PLUS_PREFIX)
          || model.startsWith(QWEN_MAX_PREFIX)
          || model.startsWith(QWEN_TURBO_PREFIX)) {
        return capability(QWEN_WINDOW, QWEN_MAX_OUTPUT, true, true, true, false);
      }
      if (model.startsWith(QWEN_VL_PREFIX)) {
        // Qwen-VL 系列是 DashScope 的视觉模型线。
        return capability(QWEN_VL_WINDOW, QWEN_VL_MAX_OUTPUT, true, true, true, true);
      }
      return null;
    }
    if (ProvidersProperties.TYPE_OPENAI.equals(providerType)) {
      // 068：DeepSeek 兼容线只支持 json_object、不支持 json_schema，按「不能」处理——
      // 由 PromptBuilder 追加确定性 Schema 指令 + ReActLoop 本地校验兜底，绝不发上游不认的 response_format。
      if (model.startsWith(DEEPSEEK_CHAT_PREFIX) || model.startsWith(DEEPSEEK_REASONER_PREFIX)) {
        return capability(DEEPSEEK_WINDOW, DEEPSEEK_MAX_OUTPUT, true, true, false, false);
      }
      if (model.startsWith(GPT_4O_PREFIX) || model.startsWith(GPT_41_PREFIX)) {
        // gpt-4o / gpt-4.1 系列支持图片输入。
        return model.startsWith(GPT_4O_PREFIX)
            ? capability(GPT4O_WINDOW, GPT4O_MAX_OUTPUT, true, true, true, true)
            : capability(GPT41_WINDOW, GPT41_MAX_OUTPUT, true, true, true, true);
      }
      if (model.startsWith(CLAUDE_VISION_PREFIX) || model.startsWith(GEMINI_PREFIX)) {
        // Claude 3.5+ / Gemini 经 OpenAI 兼容网关接入时同样具备视觉能力。
        return capability(OPENAI_VISION_WINDOW, OPENAI_VISION_MAX_OUTPUT, true, true, true, true);
      }
      return null;
    }
    return null;
  }

  private static ModelCapability capability(
      int window,
      int maxOutput,
      boolean streaming,
      boolean cacheUsage,
      boolean structuredOutput,
      boolean vision) {
    return new ModelCapability(
        window,
        maxOutput,
        streaming,
        true,
        cacheUsage,
        CapabilitySource.BUILTIN_DEFAULT,
        structuredOutput,
        vision);
  }
}
