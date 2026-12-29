package com.qualityos.boot.run;

import com.qualityos.core.hook.LifecycleHookEngine;
import com.qualityos.core.run.RunAuditReader;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.run.RunEventBus;
import com.qualityos.core.run.RunStore;
import com.qualityos.core.security.AccessAuthorizer;
import com.qualityos.core.security.DefaultAccessAuthorizer;
import com.qualityos.core.security.SensitiveDataSanitizer;
import com.qualityos.provider.ProvidersProperties;
import com.qualityos.storage.JpaRunAuditReader;
import com.qualityos.storage.JpaRunStore;
import com.qualityos.storage.LlmCallRepository;
import com.qualityos.storage.RunRepository;
import com.qualityos.storage.ToolInvocationRepository;
import com.qualityos.web.security.SecurityProperties;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 运行编排和授权的装配。 */
@Configuration
@EnableConfigurationProperties(RunProperties.class)
public class RunConfiguration {

  @Bean
  @ConditionalOnMissingBean(Clock.class)
  public Clock runClock() {
    return Clock.systemUTC();
  }

  @Bean
  public RunEventBus runEventBus(RunProperties properties) {
    return new RunEventBus(properties.subscriberQueueCapacity());
  }

  /**
   * 运行存储。
   *
   * <p>057：传入快照存储，启动对账时才能分辨「有最新快照、可尝试恢复」与「确实丢在现场」——前者保留快照并在 {@code error_message} 标 {@code
   * RECOVERABLE=UNKNOWN}，后者维持既有口径。用 {@code ObjectProvider} 可选注入：存储模块自身的 Spring 切片上下文没有这个 Bean，此时退化为
   * 018 的原始行为。
   */
  @Bean
  public RunStore runStore(
      RunRepository repository,
      org.springframework.beans.factory.ObjectProvider<
              com.qualityos.core.checkpoint.RunCheckpointStore>
          checkpointStore) {
    return new JpaRunStore(repository, checkpointStore.getIfAvailable());
  }

  @Bean
  public SensitiveDataSanitizer sensitiveDataSanitizer(
      ProvidersProperties providers,
      SecurityProperties security,
      com.qualityos.core.mcp.CredentialResolver credentialResolver,
      org.springframework.beans.factory.ObjectProvider<
              com.qualityos.boot.webhook.WebhookPropertiesBinding>
          webhookProperties,
      org.springframework.beans.factory.ObjectProvider<
              com.qualityos.boot.evidence.EvidenceProperties>
          evidenceProperties) {
    List<String> secrets = new ArrayList<>();
    if (providers != null && providers.providers() != null) {
      for (ProvidersProperties.Provider provider : providers.providers()) {
        secrets.add(provider.apiKey());
      }
    }
    if (security != null) {
      for (SecurityProperties.Token token : security.tokens()) {
        secrets.add(token.token());
      }
      secrets.add(security.gateway().sharedSecret());
    }
    // 028：MCP 凭据解析出的活跃密钥也必须进脱敏集合，否则失败摘要与工具输出会带出明文。
    if (credentialResolver != null) {
      secrets.addAll(credentialResolver.activeSecretValues());
    }
    // PRD-Q05：回调签名密钥与 S3 凭证同样是长期凭证——一旦漏登记，投递失败摘要与 031 诊断报告会把它们原样带出去。
    com.qualityos.boot.webhook.WebhookPropertiesBinding webhook =
        webhookProperties.getIfAvailable();
    if (webhook != null) {
      secrets.add(webhook.signingSecret());
    }
    com.qualityos.boot.evidence.EvidenceProperties evidence = evidenceProperties.getIfAvailable();
    if (evidence != null) {
      secrets.add(evidence.s3().accessKey());
      secrets.add(evidence.s3().secretKey());
    }
    return new SensitiveDataSanitizer(secrets);
  }

  @Bean
  public AccessAuthorizer accessAuthorizer(SecurityProperties security) {
    return new DefaultAccessAuthorizer(!security.enforced());
  }

  @Bean
  public RunAuditReader runAuditReader(
      LlmCallRepository llmCalls,
      ToolInvocationRepository toolInvocations,
      SensitiveDataSanitizer sanitizer) {
    return new JpaRunAuditReader(llmCalls, toolInvocations, sanitizer);
  }

  /**
   * 运行协调器。
   *
   * <p>PRD-Q05 在这里装三件事：分级预算策略、终态回调 Outbox、长任务心跳。三者都用 {@code ObjectProvider} 取出—— 只跑运行的轻量切片（没有回调 /
   * 证据装配）仍能启动，行为与 018 逐项一致。
   */
  @Bean
  public RunCoordinator runCoordinator(
      RunStore runStore,
      RunEventBus runEventBus,
      Clock runClock,
      RunProperties properties,
      SensitiveDataSanitizer sanitizer,
      LifecycleHookEngine lifecycleHookEngine,
      org.springframework.beans.factory.ObjectProvider<com.qualityos.core.webhook.WebhookOutbox>
          webhookOutbox) {
    RunCoordinator coordinator =
        new RunCoordinator(
            runStore,
            runEventBus,
            runClock,
            properties.defaultTimeout(),
            sanitizer,
            true,
            lifecycleHookEngine);
    coordinator.installWebhookOutbox(
        webhookOutbox.getIfAvailable(() -> com.qualityos.core.webhook.WebhookOutbox.NONE));
    coordinator.installHeartbeat(
        java.time.Duration.ofSeconds(properties.heartbeatIntervalSeconds()));
    return coordinator;
  }

  /** 分级预算策略（Web 受理端与启动对账共用的唯一来源）。 */
  @Bean
  public com.qualityos.core.run.RunBudgetPolicy runBudgetPolicy(RunProperties properties) {
    return properties.toBudgetPolicy();
  }

  @Bean
  public RunStartupReconciler runStartupReconciler(
      RunStore runStore,
      Clock runClock,
      RunProperties properties,
      org.springframework.beans.factory.ObjectProvider<com.qualityos.core.webhook.WebhookOutbox>
          webhookOutbox) {
    return new RunStartupReconciler(
        runStore,
        runClock,
        java.time.Duration.ofSeconds(properties.orphanTimeoutSeconds()),
        webhookOutbox.getIfAvailable(() -> com.qualityos.core.webhook.WebhookOutbox.NONE));
  }
}
