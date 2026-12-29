package com.qualityos.boot.react;

import com.qualityos.boot.prompt.ContextBudgetProperties;
import com.qualityos.boot.provider.ProviderRecoveryProperties;
import com.qualityos.core.agent.AgentService;
import com.qualityos.core.context.ContextLoader;
import com.qualityos.core.memory.MemoryProvider;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.prompt.PromptBuilder;
import com.qualityos.core.provider.ProviderService;
import com.qualityos.core.react.ReActLoop;
import com.qualityos.core.recovery.InterruptibleRecoverySleeper;
import com.qualityos.core.recovery.ProviderErrorClassifier;
import com.qualityos.core.recovery.ProviderRecoveryCoordinator;
import com.qualityos.core.recovery.RecoveryPolicy;
import com.qualityos.core.recovery.RecoverySleeper;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.security.SensitiveDataSanitizer;
import com.qualityos.core.session.SessionCursorCodec;
import com.qualityos.core.session.SessionManager;
import com.qualityos.core.session.SessionStore;
import com.qualityos.core.tool.ToolCatalog;
import com.qualityos.core.tool.ToolExecutor;
import com.qualityos.core.tool.ToolInvocationAuditor;
import com.qualityos.storage.JpaSessionManager;
import com.qualityos.storage.JpaToolInvocationAuditor;
import com.qualityos.storage.SessionRepository;
import com.qualityos.storage.ToolInvocationRepository;
import java.nio.file.Path;
import java.time.ZoneId;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * ReAct 运行时装配：把 core 的循环组件与本节前向契约接成一条可运行的处理链。
 *
 * <p>{@link ToolCatalog} 由第 20 节的 {@code ToolConfiguration} 提供（{@code ToolRegistry}），本配置只消费不定义；
 * {@link MemoryProvider} 由第 22 节的 {@code MemoryConfiguration} 提供（{@code
 * MemoryServiceImpl}），本配置同样只消费不定义 —— 全容器只允许这一个 Provider 定义，在此再定义会因按名解析静默改变 {@code PromptBuilder}
 * 的注入来源。会话保存由 18 节的 {@link SessionManager}（{@code JpaSessionManager}）落地—— {@code SessionManager}
 * is-a {@link SessionStore}， 故 {@code agentService} 仍按 {@link SessionStore} 注入。审计落 {@link
 * JpaToolInvocationAuditor}（原则 VI）。
 *
 * <p><b>不新增第二个 {@code TaskDecorator}</b>：全容器只允许 {@code ObservabilityConfig} 那一个（AGENTS.md §5.2）。
 */
@Configuration
@org.springframework.boot.context.properties.EnableConfigurationProperties(
    com.qualityos.boot.skill.SkillResourceProperties.class)
public class ReactConfiguration {

  @Bean
  public ToolInvocationAuditor toolInvocationAuditor(
      ToolInvocationRepository toolInvocationRepository,
      org.springframework.beans.factory.ObjectProvider<SensitiveDataSanitizer> sanitizerProvider) {
    // 048：审计入库前的最小化要与全容器唯一的脱敏器同源，否则保留字段里的秘密擦不掉。
    // 用 ObjectProvider 是因为 storage 模块自身的 Spring 测试上下文没有这个 bean。
    SensitiveDataSanitizer sanitizer = sanitizerProvider.getIfAvailable();
    return sanitizer == null
        ? new JpaToolInvocationAuditor(toolInvocationRepository)
        : JpaToolInvocationAuditor.withSanitizer(toolInvocationRepository, sanitizer);
  }

  /**
   * 声明类型必须是 {@link JpaSessionManager}，不能只写成 {@link SessionManager}。{@code toolResultRefStore}
   * 按具体类注入；工厂方法在实例化之前，Spring 只能看见这个声明类型。写成接口时，更早创建的依赖会找不到 Bean。
   */
  @Bean
  public JpaSessionManager sessionManager(
      SessionRepository sessionRepository, @Value("${spring.datasource.url:}") String url) {
    return new JpaSessionManager(
        sessionRepository, new SessionCursorCodec(), url.startsWith("jdbc:sqlite:"));
  }

  /**
   * 上下文来源加载（046 起带单文件上限与工作区级 bootstrap 默认清单；050 起带 Skill 资源上限）。
   *
   * <p>27 节：工作区根可被 {@code qualityos.root} 系统属性整体改写（默认 {@code .qualityos}），agents / bootstrap /
   * skills 一起跟随；046 的默认清单定位根与 {@code Profile.bootstrap()} 相同（都是该工作区根），不另起根目录语义。
   *
   * <p>默认清单为空时装配出的加载器与 046 之前逐字节一致（单文件上限除外，其默认值远高于正常规则文件）。
   */
  @Bean
  public ContextLoader contextLoader(
      @Value("${workspace.root:.qualityos}") String workspaceRoot,
      ContextBudgetProperties properties,
      com.qualityos.boot.skill.SkillResourceProperties skillResourceProperties) {
    Path root = Path.of(workspaceRoot);
    return new ContextLoader(
        root.resolve("agents"),
        root,
        root.resolve("skills"),
        properties.bootstrapDefaults(),
        properties.maxRuleFileBytes(),
        skillResourceProperties.maxResourceBytes());
  }

  /**
   * 019：注入预算策略、估算器、引用 / 摘要存储与摘要器。后四个均由 {@code ContextBudgetConfiguration} 提供；无 provider 的轻量上下文里
   * 摘要器可缺席（按可空注入），预算与引用照常生效。
   */
  @Bean
  public PromptBuilder promptBuilder(
      ContextLoader contextLoader,
      ToolCatalog toolCatalog,
      MemoryProvider memoryProvider,
      @Value("${qualityos.timezone:}") String timezone,
      com.qualityos.core.prompt.ContextBudgetPolicy contextBudgetPolicy,
      com.qualityos.core.prompt.TokenEstimator tokenEstimator,
      com.qualityos.core.prompt.ToolResultRefStore toolResultRefStore,
      com.qualityos.core.prompt.SessionSummaryStore sessionSummaryStore,
      com.qualityos.core.tool.ToolAuthorizationService toolAuthorizationService,
      com.qualityos.core.tool.SessionToolDiscoveryState sessionToolDiscoveryState,
      org.springframework.beans.factory.ObjectProvider<com.qualityos.core.prompt.SessionSummarizer>
          sessionSummarizer,
      // 044：旧 read_file 结果的核验器。用 ObjectProvider 可选注入——无文件保护装配的轻量上下文
      // （如只跑提示词的单测切片）仍能启动，此时按「无法确认版本」的安全默认处理。
      org.springframework.beans.factory.ObjectProvider<
              com.qualityos.core.prompt.ReadStalenessChecker>
          readStalenessChecker,
      // 047：取舍诊断的暂存与开关。默认关闭；即使关闭也注入存储，读端点据此区分「没有诊断」与「运行不存在」。
      org.springframework.beans.factory.ObjectProvider<
              com.qualityos.core.prompt.ContextDiagnosticsStore>
          contextDiagnosticsStore,
      // 068：模型能力注册表。可选注入——只跑提示词的轻量切片没有 provider 配置，此时按「不支持原生结构化输出」
      // 处理：多一段确定性的 Schema 指令，绝不因此启动失败。
      org.springframework.beans.factory.ObjectProvider<
              com.qualityos.core.provider.ModelCapabilityRegistry>
          modelCapabilityRegistry,
      com.qualityos.boot.prompt.ContextBudgetProperties contextBudgetProperties,
      // PRD-Q04：图片 token 基线与原图保留轮数。用 ObjectProvider 可选注入——只跑提示词的轻量切片没有媒体装配，
      // 此时回落到 ImageTokenBudget.DEFAULT 与 2 轮（与契约默认一致）。
      org.springframework.beans.factory.ObjectProvider<com.qualityos.core.prompt.ImageTokenBudget>
          imageTokenBudget,
      org.springframework.beans.factory.ObjectProvider<com.qualityos.boot.media.MediaProperties>
          mediaProperties) {
    // 未配置时回落 JVM 默认时区（兼容现有部署）；配置了就按 IANA 名解析。
    // 不用 TimeZone.getTimeZone——它对非法 ID 静默回落 GMT，配错时区却毫无提示（同 AgentScheduler 的踩坑记录）。
    ZoneId zone =
        (timezone == null || timezone.isBlank())
            ? ZoneId.systemDefault()
            : ZoneId.of(timezone.trim());
    return new PromptBuilder(
        contextLoader,
        toolCatalog,
        memoryProvider,
        zone,
        contextBudgetPolicy,
        tokenEstimator,
        toolResultRefStore,
        sessionSummaryStore,
        sessionSummarizer.getIfAvailable(),
        toolAuthorizationService,
        sessionToolDiscoveryState,
        readStalenessChecker.getIfAvailable(),
        contextDiagnosticsStore.getIfAvailable(),
        contextBudgetProperties.diagnosticsEnabled(),
        modelCapabilityRegistry.getIfAvailable(),
        imageTokenBudget.getIfAvailable(),
        retainRecentImageTurns(mediaProperties));
  }

  /** PRD-Q04：原图保留轮数（未装配媒体配置时用契约默认值 2）。 */
  private static int retainRecentImageTurns(
      org.springframework.beans.factory.ObjectProvider<com.qualityos.boot.media.MediaProperties>
          media) {
    com.qualityos.boot.media.MediaProperties properties = media.getIfAvailable();
    return properties == null
        ? com.qualityos.core.prompt.PromptBuilder.DEFAULT_RETAIN_RECENT_IMAGE_TURNS
        : properties.retainRecentImageTurns();
  }

  /**
   * 021：执行期授权交集。022 起再接入审批目标解析、沙箱预检与执行阶段 CAS。
   *
   * <p>057：可选注入快照服务，在工具真正执行前 / 结果回填后写 {@code PRE_TOOL} / {@code POST_TOOL_RESULT}。用 {@code
   * ObjectProvider} 是因为只跑 ReAct 循环的轻量切片没有这个 Bean，此时执行语义与 043 逐项一致。
   */
  @Bean
  public ToolExecutor toolExecutor(
      ToolCatalog toolCatalog,
      ToolInvocationAuditor toolInvocationAuditor,
      SensitiveDataSanitizer sensitiveDataSanitizer,
      com.qualityos.core.tool.ToolAuthorizationService toolAuthorizationService,
      com.qualityos.core.interaction.InteractionPolicy interactionPolicy,
      com.qualityos.core.interaction.TargetVersionResolver targetVersionResolver,
      com.qualityos.core.interaction.InteractionSandboxChecker interactionSandboxChecker,
      com.qualityos.core.interaction.InteractionStore interactionStore,
      java.time.Clock clock,
      com.qualityos.core.tool.ToolInvocationIdLookup toolInvocationIdLookup,
      com.qualityos.core.filechange.TaskWorkspaceStore taskWorkspaceStore,
      com.qualityos.core.hook.LifecycleHookEngine lifecycleHookEngine,
      com.qualityos.core.preflight.PreflightToolGate preflightToolGate,
      com.qualityos.core.tool.ToolPreExecutionGuard toolPreExecutionGuard,
      org.springframework.beans.factory.ObjectProvider<
              com.qualityos.core.checkpoint.RunCheckpointService>
          checkpointService) {
    return new ToolExecutor(
        toolCatalog,
        toolInvocationAuditor,
        sensitiveDataSanitizer,
        toolAuthorizationService,
        interactionPolicy,
        targetVersionResolver,
        interactionSandboxChecker,
        interactionStore,
        clock,
        toolInvocationIdLookup,
        taskWorkspaceStore,
        lifecycleHookEngine,
        preflightToolGate,
        toolPreExecutionGuard,
        checkpointService.getIfAvailable());
  }

  /** 021：单轮工具并行调度器（连续只读有界并发 + 写屏障 + 原序回填 + 取消门禁）。 */
  @Bean
  public com.qualityos.core.tool.ParallelToolDispatcher parallelToolDispatcher(
      ToolExecutor toolExecutor,
      ToolCatalog toolCatalog,
      com.qualityos.boot.tool.ToolParallelProperties parallelProperties,
      java.time.Clock clock) {
    return new com.qualityos.core.tool.ParallelToolDispatcher(
        toolExecutor, toolCatalog, parallelProperties.getMaxConcurrency(), clock);
  }

  /** 032：恢复策略（默认关闭；启动期失败快校验配置合法性）。 */
  @Bean
  public RecoveryPolicy recoveryPolicy(ProviderRecoveryProperties recoveryProperties) {
    return recoveryProperties.toPolicy();
  }

  /** 032：虚拟线程安全的可取消等待实现（ReentrantLock + Condition，严禁 synchronized）。 */
  @Bean
  public RecoverySleeper recoverySleeper(java.time.Clock clock) {
    return new InterruptibleRecoverySleeper(clock);
  }

  /** 032：步骤级模型故障恢复协调器；策略关闭时仍负责分类与审计，但不发起追加调用。 */
  @Bean
  public ProviderRecoveryCoordinator providerRecoveryCoordinator(
      ProviderService providerService,
      PromptBuilder promptBuilder,
      ProviderErrorClassifier providerErrorClassifier,
      RecoveryPolicy recoveryPolicy,
      com.qualityos.core.prompt.ContextBudgetPolicy contextBudgetPolicy,
      RecoverySleeper recoverySleeper,
      java.time.Clock clock,
      SensitiveDataSanitizer sensitiveDataSanitizer) {
    return new ProviderRecoveryCoordinator(
        providerService,
        promptBuilder,
        providerErrorClassifier,
        recoveryPolicy,
        contextBudgetPolicy,
        recoverySleeper,
        clock,
        sensitiveDataSanitizer);
  }

  @Bean
  public ReActLoop reActLoop(
      ProviderService providerService,
      PromptBuilder promptBuilder,
      ToolExecutor toolExecutor,
      com.qualityos.core.tool.ParallelToolDispatcher parallelToolDispatcher,
      ProviderRecoveryCoordinator providerRecoveryCoordinator) {
    return new ReActLoop(
        providerService,
        promptBuilder,
        toolExecutor,
        parallelToolDispatcher,
        providerRecoveryCoordinator);
  }

  @Bean
  public AgentService agentService(
      ProfileRegistry profileRegistry,
      ReActLoop reActLoop,
      SessionStore sessionStore,
      RunCoordinator runCoordinator,
      com.qualityos.core.interaction.InteractionStore interactionStore,
      java.time.Clock clock,
      org.springframework.beans.factory.ObjectProvider<com.qualityos.core.memory.MemoryExtractor>
          memoryExtractor) {
    // 027：把终态后候选提取挂成单向监听器；提取器缺席时监听器为 null，既有行为不变。
    com.qualityos.core.memory.MemoryExtractor extractor = memoryExtractor.getIfAvailable();
    com.qualityos.core.memory.PostRunMemoryExtractionListener listener =
        extractor == null ? null : extractor::submitAsync;
    return new AgentService(
        profileRegistry,
        reActLoop,
        sessionStore,
        runCoordinator,
        interactionStore,
        clock,
        listener);
  }
}
