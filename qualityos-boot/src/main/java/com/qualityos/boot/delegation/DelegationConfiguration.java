package com.qualityos.boot.delegation;

import com.qualityos.boot.filechange.FileChangeProperties;
import com.qualityos.core.agent.AgentService;
import com.qualityos.core.delegation.DefaultDelegationServiceImpl;
import com.qualityos.core.delegation.DelegationQuotaManager;
import com.qualityos.core.delegation.DelegationService;
import com.qualityos.core.delegation.DelegationSettings;
import com.qualityos.core.delegation.WorkOrderStore;
import com.qualityos.core.filechange.TaskWorkspaceService;
import com.qualityos.core.interaction.InteractionService;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.run.RunAuditReader;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.security.AccessAuthorizer;
import com.qualityos.core.security.SensitiveDataSanitizer;
import com.qualityos.core.session.SessionManager;
import com.qualityos.core.tool.ToolCatalog;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

/**
 * 023：受控子 Agent 委派装配。
 *
 * <p>{@code ToolCatalog} 以 {@code @Lazy} 注入：{@code ToolRegistry} 装配时要注册 {@code
 * DelegationTools}（依赖本服务）， 两者构成构造期环——延迟代理即打破，运行期调用时目录早已就绪（与 021 {@code toolAuthorizationService}
 * 同范式）。
 */
@Configuration
@EnableConfigurationProperties(DelegationProperties.class)
public class DelegationConfiguration {

  @Bean
  public DelegationSettings delegationSettings(DelegationProperties properties) {
    return properties.toSettings();
  }

  @Bean
  public DelegationQuotaManager delegationQuotaManager(DelegationSettings settings) {
    return new DelegationQuotaManager(
        settings.maxConcurrentPerParent(), settings.maxConcurrentGlobal());
  }

  /**
   * 023 派工编排。054 起返回类型写具体实现（而不是 {@link DelegationService} 接口）。
   *
   * <p>{@code TaskWorkspaceService} 以 {@link ObjectProvider} 可选注入：本机未装配 025（轻量装配 / 单独跑 boot
   * 切片）时仍能启动， 此时写入门禁开启的写工单会在授权阶段被 {@code WRITE_REQUIRES_TASK_WORKSPACE}
   * 拒绝——fail-closed，绝不无隔离地放行写工具。
   *
   * <p>为什么声明具体类型：实现同时提供 023 的委派服务与 054 的续派查询端口；Spring 按工厂方法**声明**的返回类型判定 Bean
   * 类型，声明成接口时按端口类型注入会解析不到。早期为此额外注册了一个同实例的端口 Bean，结果容器里出现两个 {@code DelegationContinuationIndex}
   * 候选，按类型注入反而报「不唯一」。写具体类型后两个端口各只有一个 Bean。
   */
  @Bean
  public DefaultDelegationServiceImpl delegationService(
      ProfileRegistry profileRegistry,
      SessionManager sessionManager,
      AgentService agentService,
      RunCoordinator runCoordinator,
      WorkOrderStore workOrderStore,
      @Lazy ToolCatalog toolCatalog,
      DelegationSettings settings,
      DelegationQuotaManager quotaManager,
      RunAuditReader auditReader,
      AccessAuthorizer authorizer,
      ObjectProvider<InteractionService> interactionServiceProvider,
      ObjectProvider<TaskWorkspaceService> taskWorkspaceServiceProvider,
      SensitiveDataSanitizer sanitizer,
      Clock clock,
      ObjectProvider<FileChangeProperties> fileChangeProperties) {
    DefaultDelegationServiceImpl service =
        new DefaultDelegationServiceImpl(
            profileRegistry,
            sessionManager,
            agentService,
            runCoordinator,
            workOrderStore,
            toolCatalog,
            settings,
            quotaManager,
            auditReader,
            authorizer,
            interactionServiceProvider.getIfAvailable(),
            sanitizer,
            clock,
            taskWorkspaceServiceProvider.getIfAvailable());
    bindCrossAgentGitSource(service, fileChangeProperties.getIfAvailable());
    return service;
  }

  /** Git worktree 已启用且白名单首项非空时，把它作为跨 Agent 写工单的源仓库。 */
  private static void bindCrossAgentGitSource(
      DefaultDelegationServiceImpl service, FileChangeProperties properties) {
    if (properties == null || properties.getGitWorktree() == null) {
      return;
    }
    FileChangeProperties.GitWorktree git = properties.getGitWorktree();
    if (!git.isEnabled()) {
      return;
    }
    List<String> roots = git.getAllowedRepoRoots();
    if (roots.isEmpty() || roots.get(0) == null || roots.get(0).isBlank()) {
      return;
    }
    service.crossAgentGitSource(Path.of(roots.get(0)));
  }
}
