package com.qualityos.boot.eval;

import com.qualityos.core.profile.Profile;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.provider.ProviderRequest;
import com.qualityos.core.provider.ProviderResponse;
import com.qualityos.core.provider.ProviderService;
import com.qualityos.core.schema.OutputSchemaSpec;
import com.qualityos.core.schema.QaSchemaCatalog;
import com.qualityos.eval.LlmJudgeEvalScorer;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;

/**
 * 生产环境的 LLM-as-a-Judge 裁判适配器（PRD-Q09）。
 *
 * <p>仅当评测请求显式传了 {@code judgeProfile} 或配置了 {@code qualityos.eval.judge-profile} 时才激活； 未指定时 {@link
 * #supports(String)} 返回 {@code false}，题目保持 {@code SKIPPED} 而不额外触发模型调用。
 *
 * <p>调用裁判模型时不暴露任何工具（{@code availableTools = List.of()}），并附带 {@code eval.judge_score.v1}
 * 结构化输出契约，让支持原生 JSON Schema 的上游直接约束格式。
 */
final class ProviderJudgeModel implements LlmJudgeEvalScorer.JudgeModel {

  private static final String JUDGE_SCHEMA = "eval.judge_score.v1";

  private final ObjectProvider<ProfileRegistry> profiles;

  private final ObjectProvider<ProviderService> providers;

  private final QaSchemaCatalog schemas;

  private final String defaultJudgeProfile;

  ProviderJudgeModel(
      ObjectProvider<ProfileRegistry> profiles,
      ObjectProvider<ProviderService> providers,
      QaSchemaCatalog schemas,
      String defaultJudgeProfile) {
    this.profiles = profiles;
    this.providers = providers;
    this.schemas = schemas == null ? QaSchemaCatalog.shared() : schemas;
    this.defaultJudgeProfile = blankToNull(defaultJudgeProfile);
  }

  @Override
  public boolean supports(String judgeProfile) {
    return resolveProfileName(judgeProfile) != null
        && profiles.getIfAvailable() != null
        && providers.getIfAvailable() != null;
  }

  @Override
  public String complete(String prompt) {
    return complete(null, prompt);
  }

  @Override
  public String complete(String judgeProfile, String prompt) {
    String profileName = resolveProfileName(judgeProfile);
    if (profileName == null) {
      throw new IllegalStateException("未指定裁判 Profile，无法调用裁判模型");
    }
    ProfileRegistry registry = profiles.getIfAvailable();
    ProviderService providerService = providers.getIfAvailable();
    if (registry == null || providerService == null) {
      throw new IllegalStateException("ProfileRegistry 或 ProviderService 未装配");
    }
    Profile profile = registry.get(profileName);
    if (profile == null) {
      throw new IllegalArgumentException("裁判 Profile 未注册: " + profileName);
    }
    OutputSchemaSpec schema = schemas.resolve(JUDGE_SCHEMA);
    ProviderRequest request = new ProviderRequest(prompt, List.of(), List.of(), schema);
    ProviderResponse response = providerService.chat("eval-judge:" + profileName, profile, request);
    return response == null || response.content() == null ? "" : response.content();
  }

  private String resolveProfileName(String requested) {
    String explicit = blankToNull(requested);
    return explicit != null ? explicit : defaultJudgeProfile;
  }

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value.trim();
  }
}
