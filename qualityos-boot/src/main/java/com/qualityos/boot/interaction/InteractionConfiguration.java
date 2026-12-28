package com.qualityos.boot.interaction;

import com.qualityos.core.agent.AgentService;
import com.qualityos.core.interaction.ActionReconciliationProbe;
import com.qualityos.core.interaction.CompositeTargetVersionResolver;
import com.qualityos.core.interaction.DefaultInteractionServiceImpl;
import com.qualityos.core.interaction.InteractionPolicy;
import com.qualityos.core.interaction.InteractionResumeScheduler;
import com.qualityos.core.interaction.InteractionSandboxChecker;
import com.qualityos.core.interaction.InteractionService;
import com.qualityos.core.interaction.InteractionStore;
import com.qualityos.core.interaction.TargetVersionResolver;
import com.qualityos.core.notify.NotifyChannelStore;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.run.RunStore;
import com.qualityos.core.security.AccessAuthorizer;
import com.qualityos.core.security.SensitiveDataSanitizer;
import com.qualityos.core.session.SessionManager;
import com.qualityos.core.tool.ToolInvocationAuditor;
import com.qualityos.storage.JpaInteractionStore;
import com.qualityos.storage.RunInteractionRepository;
import com.qualityos.storage.ToolInvocationRepository;
import com.qualityos.tool.interaction.FileTargetVersionResolver;
import com.qualityos.tool.interaction.HttpTargetVersionResolver;
import com.qualityos.tool.interaction.NotifyTargetVersionResolver;
import com.qualityos.tool.interaction.SandboxInteractionChecker;
import com.qualityos.tool.interaction.ShellTargetVersionResolver;
import com.qualityos.tool.sandbox.Sandbox;
import java.time.Clock;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.AsyncTaskExecutor;

/** 022：交互领域、目标版本解析、沙箱预检、恢复调度与服务装配。 */
@Configuration
@EnableConfigurationProperties(InteractionProperties.class)
public class InteractionConfiguration {

  @Bean
  public InteractionStore interactionStore(RunInteractionRepository repository) {
    return new JpaInteractionStore(repository);
  }

  @Bean
  public InteractionPolicy interactionPolicy(
      InteractionProperties properties, RunCoordinator runCoordinator) {
    // 转换单点收在 InteractionProperties.toPolicy()：审批清单是「配置即完整清单」，
    // 这里不再重组参数，否则绑定与生效两处会各有一套默认值。
    InteractionPolicy policy = properties.toPolicy();
    runCoordinator.usePolicy(policy);
    return policy;
  }

  @Bean
  public ToolInvocationEvidence toolInvocationEvidence(
      ToolInvocationRepository toolInvocationRepository,
      ToolInvocationAuditor toolInvocationAuditor) {
    return new ToolInvocationEvidence(toolInvocationRepository, toolInvocationAuditor);
  }

  @Bean
  public TargetVersionResolver targetVersionResolver(
      NotifyChannelStore notifyChannelStore,
      SensitiveDataSanitizer sanitizer,
      com.qualityos.core.filechange.FileChangePolicy fileChangePolicy) {
    return new CompositeTargetVersionResolver(
        List.of(
            new NotifyTargetVersionResolver(notifyChannelStore),
            new HttpTargetVersionResolver(),
            // 042：文件类写工具的审批预览与 025 的变更记录用同一个上限与同一个脱敏器。
            new FileTargetVersionResolver(sanitizer, fileChangePolicy.maxDiffPreviewBytes()),
            new ShellTargetVersionResolver()),
        sanitizer);
  }

  @Bean
  public InteractionSandboxChecker interactionSandboxChecker(
      Sandbox sandbox, NotifyChannelStore notifyChannelStore) {
    return new SandboxInteractionChecker(sandbox, notifyChannelStore);
  }

  @Bean
  public InteractionResumeScheduler interactionResumeScheduler(
      @Qualifier("agentCallTaskExecutor") AsyncTaskExecutor agentCallTaskExecutor,
      AgentService agentService,
      SessionManager sessionManager,
      RunStore runStore,
      InteractionStore interactionStore,
      RunCoordinator runCoordinator) {
    return new InteractionResumeSchedulerImpl(
        agentCallTaskExecutor,
        agentService,
        sessionManager,
        runStore,
        interactionStore,
        runCoordinator);
  }

  @Bean
  public InteractionService interactionService(
      InteractionStore interactionStore,
      RunStore runStore,
      RunCoordinator runCoordinator,
      AccessAuthorizer accessAuthorizer,
      InteractionPolicy interactionPolicy,
      InteractionResumeScheduler interactionResumeScheduler,
      ActionReconciliationProbe actionReconciliationProbe,
      Clock clock) {
    return new DefaultInteractionServiceImpl(
        interactionStore,
        runStore,
        runCoordinator,
        accessAuthorizer,
        interactionPolicy,
        interactionResumeScheduler,
        actionReconciliationProbe,
        clock);
  }

  @Bean
  public InteractionStartupReconciler interactionStartupReconciler(
      InteractionService interactionService) {
    return new InteractionStartupReconciler(interactionService);
  }

  @Bean
  public InteractionExpirySweeper interactionExpirySweeper(InteractionService interactionService) {
    return new InteractionExpirySweeper(interactionService);
  }
}
