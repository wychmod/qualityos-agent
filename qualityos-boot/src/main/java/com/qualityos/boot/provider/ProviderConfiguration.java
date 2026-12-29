package com.qualityos.boot.provider;

import com.qualityos.core.provider.LlmCallAuditor;
import com.qualityos.core.provider.ModelCapabilityRegistry;
import com.qualityos.core.provider.ProviderHealthProbe;
import com.qualityos.core.provider.ProviderService;
import com.qualityos.core.recovery.ProviderErrorClassifier;
import com.qualityos.core.security.SensitiveDataSanitizer;
import com.qualityos.provider.ConfiguredModelCapabilityRegistry;
import com.qualityos.provider.HttpProviderHealthProbe;
import com.qualityos.provider.ProviderChatModelFactory;
import com.qualityos.provider.ProvidersProperties;
import com.qualityos.provider.SpringAiProviderErrorClassifier;
import com.qualityos.provider.SpringAiProviderServiceImpl;
import com.qualityos.provider.ToolSchemaAdapter;
import com.qualityos.storage.JpaLlmCallAuditor;
import com.qualityos.storage.LlmCallRepository;
import java.time.Clock;
import java.util.Map;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Provider 装配：清单校验（失败快、点名）→ 显式构造 ChatModel 映射 → 适配器 → 审计 → ProviderService。
 *
 * <p>ChatModel 映射不注册为 bean——显式映射表只交给 ProviderService 的内部路由（宪法原则 IV）。
 */
@Configuration
@EnableConfigurationProperties({ProvidersProperties.class, ProviderRecoveryProperties.class})
public class ProviderConfiguration {

  @Bean
  public ToolSchemaAdapter toolSchemaAdapter() {
    return new ToolSchemaAdapter();
  }

  @Bean
  public LlmCallAuditor llmCallAuditor(LlmCallRepository llmCallRepository) {
    return new JpaLlmCallAuditor(llmCallRepository);
  }

  /** 26 节 /info 的实时连通探测：只做 HTTP 可达性判断，不调模型、不耗 token。 */
  @Bean
  public ProviderHealthProbe providerHealthProbe(ProvidersProperties providersProperties) {
    return new HttpProviderHealthProbe(providersProperties);
  }

  /** 032：按原因恢复的确定性故障分类器（OpenAI / DashScope / Mock 协议差异收敛在 provider 模块）。 */
  @Bean
  public ProviderErrorClassifier providerErrorClassifier(
      ProvidersProperties providersProperties,
      SensitiveDataSanitizer sensitiveDataSanitizer,
      Clock clock) {
    return new SpringAiProviderErrorClassifier(providersProperties, sensitiveDataSanitizer, clock);
  }

  @Bean
  public ProviderService providerService(
      ProvidersProperties providersProperties,
      ToolSchemaAdapter toolSchemaAdapter,
      LlmCallAuditor llmCallAuditor,
      ModelCapabilityRegistry modelCapabilityRegistry,
      ProviderErrorClassifier providerErrorClassifier,
      // PRD-Q04：受管媒体读取口。用 ObjectProvider 可选注入——只跑 provider 的轻量切片没有媒体装配，
      // 此时含图消息降级为占位文本而不是启动失败。
      org.springframework.beans.factory.ObjectProvider<com.qualityos.core.media.MediaStore>
          mediaStore) {
    providersProperties.validate();
    Map<String, ChatModel> models = new ProviderChatModelFactory().build(providersProperties);
    return new SpringAiProviderServiceImpl(
        models,
        providersProperties,
        toolSchemaAdapter,
        llmCallAuditor,
        modelCapabilityRegistry,
        providerErrorClassifier,
        mediaStore.getIfAvailable());
  }

  /** 020：显式配置 > 内置基线 > 保守兜底的能力注册表，供预算 / 流式 / 前置校验共享。 */
  @Bean
  public ModelCapabilityRegistry modelCapabilityRegistry(ProvidersProperties providersProperties) {
    return new ConfiguredModelCapabilityRegistry(providersProperties);
  }

  /** 031：从同一份 provider 显式清单装配只读诊断视图源（不构造模型、零网络）。 */
  @Bean
  public com.qualityos.core.diagnostics.ProviderDiagnosticsSource providerDiagnosticsSource(
      ProvidersProperties providersProperties) {
    return new ProvidersDiagnosticsSource(providersProperties);
  }
}
