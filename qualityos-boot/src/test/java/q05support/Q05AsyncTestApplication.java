package q05support;

import com.qualityos.core.agent.AgentService;
import com.qualityos.core.context.ContextLoader;
import com.qualityos.core.hook.LifecycleHookEngine;
import com.qualityos.core.memory.MemoryProvider;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.prompt.PromptBuilder;
import com.qualityos.core.provider.LlmCallAuditor;
import com.qualityos.core.provider.ProviderService;
import com.qualityos.core.react.ReActLoop;
import com.qualityos.core.run.AsyncRunService;
import com.qualityos.core.run.AuditRunSummaryReader;
import com.qualityos.core.run.RunBudgetPolicy;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.run.RunEventBus;
import com.qualityos.core.run.RunStore;
import com.qualityos.core.run.RunSummaryReader;
import com.qualityos.core.security.DefaultAccessAuthorizer;
import com.qualityos.core.security.SensitiveDataSanitizer;
import com.qualityos.core.session.SessionManager;
import com.qualityos.core.tool.QualityTool;
import com.qualityos.core.tool.ToolCatalog;
import com.qualityos.core.tool.ToolExecutor;
import com.qualityos.core.tool.ToolInvocationAuditor;
import com.qualityos.provider.ProvidersProperties;
import com.qualityos.provider.SpringAiProviderServiceImpl;
import com.qualityos.provider.ToolSchemaAdapter;
import com.qualityos.storage.JpaLlmCallAuditor;
import com.qualityos.storage.JpaRunAuditReader;
import com.qualityos.storage.JpaRunStore;
import com.qualityos.storage.JpaSessionManager;
import com.qualityos.storage.JpaToolInvocationAuditor;
import com.qualityos.storage.LlmCallRepository;
import com.qualityos.storage.RunRepository;
import com.qualityos.storage.SessionRepository;
import com.qualityos.storage.ToolInvocationRepository;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.context.annotation.Bean;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

/**
 * PRD-Q05 异步长运行测试引导类：真 SQLite（V1→V27 全量迁移）+ 真 JPA + 真装配的运行协调器 / ReAct 链路。
 *
 * <p>刻意放在 {@code com.qualityos} 之外的 {@code q05support} 包（同 Q04 的先例）：本仓库的整机测试用
 * {@code @SpringBootApplication(scanBasePackages = "com.qualityos")} 启动 {@code QualityOsRuntime}，
 * 若引导类也落在该包下，会被它们当作组件扫进去，造成重复的 JPA 仓库定义。
 *
 * <p><b>为什么手工装配 ReAct 链</b>：{@code ReactConfiguration} 依赖一整套 web / memory / knowledge / filechange
 * 切片；这里只取「运行协调器 + 循环 + 执行器 + 审计」这条与 Q05 直接相关的路径。装配的<b>每一件</b>都是生产同一个类 （{@code RunCoordinator} /
 * {@code ReActLoop} / {@code ToolExecutor} / {@code AsyncRunService}），只有模型是脚本化的。
 */
@SpringBootApplication
@EnableJpaRepositories(basePackages = "com.qualityos.storage")
@EntityScan(basePackages = "com.qualityos.storage")
public class Q05AsyncTestApplication {

  private static final Path WORKSPACE = workspace();

  /** 上下文加载器：没有任何规则文件，system prompt 为空（避免工作区差异影响轮数）。 */
  @Bean
  public ContextLoader q05ContextLoader() {
    return new ContextLoader(WORKSPACE.resolve("agents"), WORKSPACE, WORKSPACE.resolve("skills"));
  }

  /** 会话管理（真 JPA）。 */
  @Bean
  public SessionManager sessionManager(SessionRepository repository) {
    return new JpaSessionManager(repository);
  }

  /** 模型审计（真 JPA）。 */
  @Bean
  public LlmCallAuditor llmCallAuditor(LlmCallRepository repository) {
    return new JpaLlmCallAuditor(repository);
  }

  /** 工具审计（真 JPA）。 */
  @Bean
  public ToolInvocationAuditor toolInvocationAuditor(ToolInvocationRepository repository) {
    return new JpaToolInvocationAuditor(repository);
  }

  /** 唯一脱敏器（与生产同口径：无已配置密钥的实例）。 */
  @Bean
  public SensitiveDataSanitizer sensitiveDataSanitizer() {
    return new SensitiveDataSanitizer(List.of());
  }

  /** 运行事件总线（协调器构造需要）。 */
  @Bean
  public RunEventBus runEventBus() {
    return new RunEventBus(256);
  }

  /** 运行存储（真 JPA）。 */
  @Bean
  public RunStore runStore(RunRepository repository) {
    return new JpaRunStore(repository);
  }

  /** 审计读取口（真 JPA）。 */
  @Bean
  public JpaRunAuditReader runAuditReader(
      LlmCallRepository llmCalls,
      ToolInvocationRepository toolInvocations,
      SensitiveDataSanitizer sanitizer) {
    return new JpaRunAuditReader(llmCalls, toolInvocations, sanitizer);
  }

  /** 运行摘要读取口（035）：从真审计汇总。 */
  @Bean
  public RunSummaryReader runSummaryReader(JpaRunAuditReader runAuditReader) {
    return new AuditRunSummaryReader(runAuditReader);
  }

  /** 运行协调器（与生产同一个类；心跳启用，便于断言 {@code heartbeat_at} 被刷新）。 */
  @Bean
  public RunCoordinator runCoordinator(
      RunStore runStore,
      RunEventBus bus,
      Clock clock,
      SensitiveDataSanitizer sanitizer,
      LifecycleHookEngine lifecycleHookEngine) {
    RunCoordinator coordinator =
        new RunCoordinator(
            runStore, bus, clock, Duration.ofSeconds(60), sanitizer, true, lifecycleHookEngine);
    // 测试把心跳间隔压到 200ms：生产默认 15 秒会让用例等太久，而这里验证的是「机制生效」。
    coordinator.installHeartbeat(Duration.ofMillis(200));
    return coordinator;
  }

  /** 分级预算：异步封顶取契约默认值（12 轮 < 50，越界用例自己声明 51）。 */
  @Bean
  public RunBudgetPolicy runBudgetPolicy() {
    return new RunBudgetPolicy(1800, 50, Duration.ofSeconds(15), Duration.ofSeconds(60), 16, 4);
  }

  /** 异步执行器：每任务一条虚拟线程。 */
  @Bean(destroyMethod = "close")
  public ExecutorService q05AsyncExecutor() {
    return new ThreadPoolExecutor(
        0,
        Integer.MAX_VALUE,
        60L,
        TimeUnit.SECONDS,
        new SynchronousQueue<>(),
        Thread.ofVirtual().name("q05-async-", 0).factory());
  }

  /** 异步受理服务（被测对象）。 */
  @Bean
  public AsyncRunService asyncRunService(
      AgentService agentService,
      RunCoordinator runCoordinator,
      RunStore runStore,
      RunBudgetPolicy runBudgetPolicy,
      ExecutorService q05AsyncExecutor,
      Clock clock) {
    return new AsyncRunService(
        agentService, runCoordinator, runStore, runBudgetPolicy, q05AsyncExecutor, clock);
  }

  /** 只有一个脚本化只读工具的目录。 */
  @Bean
  public ToolCatalog q05ToolCatalog() {
    QualityTool probe = new EchoProbeTool();
    return new ToolCatalog() {
      @Override
      public List<QualityTool> toolsFor(Profile profile) {
        return List.of(probe);
      }

      @Override
      public QualityTool find(String name) {
        return EchoProbeTool.NAME.equals(name) ? probe : null;
      }
    };
  }

  /** 工具执行器（生产同一个类；未启用的协作者一律 null）。 */
  @Bean
  public ToolExecutor toolExecutor(
      ToolCatalog q05ToolCatalog,
      ToolInvocationAuditor toolInvocationAuditor,
      SensitiveDataSanitizer sensitiveDataSanitizer) {
    return new ToolExecutor(q05ToolCatalog, toolInvocationAuditor, sensitiveDataSanitizer);
  }

  /** 提示词组装：无记忆、无预算策略、无引用的最小可用装配。 */
  @Bean
  public PromptBuilder promptBuilder(ContextLoader q05ContextLoader, ToolCatalog q05ToolCatalog) {
    MemoryProvider noMemory = profile -> null;
    return new PromptBuilder(q05ContextLoader, q05ToolCatalog, noMemory);
  }

  /** 模型服务：脚本化模型，其余（协议转换、审计）全真。 */
  @Bean
  public ProviderService providerService(LlmCallAuditor llmCallAuditor) {
    ProvidersProperties.Provider provider =
        new ProvidersProperties.Provider("scripted", "mock", null, null);
    return new SpringAiProviderServiceImpl(
        Map.of("scripted", new ScriptedLoopChatModel(EchoProbeTool.NAME, 12)),
        new ProvidersProperties(List.of(provider)),
        new ToolSchemaAdapter(),
        llmCallAuditor);
  }

  /** ReAct 循环（生产同一个类）。 */
  @Bean
  public ReActLoop reActLoop(
      ProviderService providerService, PromptBuilder promptBuilder, ToolExecutor toolExecutor) {
    return new ReActLoop(providerService, promptBuilder, toolExecutor);
  }

  /** Agent 入口（生产同一个类）。 */
  @Bean
  public AgentService agentService(
      ProfileRegistry profileRegistry,
      ReActLoop reActLoop,
      SessionManager sessionManager,
      RunCoordinator runCoordinator) {
    return new AgentService(profileRegistry, reActLoop, sessionManager, runCoordinator);
  }

  /**
   * 测试时钟：可推进的 {@link com.qualityos.core.run.MutableClock}。
   *
   * <p>心跳断言不能靠「运行够久自然跨过间隔」——mock 运行只有百毫秒级，短于 200ms 心跳间隔， 那样写会在不同机器上随机红。用可推进时钟显式跨过间隔，才是确定性验证。
   */
  @Bean
  public com.qualityos.core.run.MutableClock q05Clock() {
    return new com.qualityos.core.run.MutableClock(java.time.Instant.parse("2026-12-29T00:00:00Z"));
  }

  /** 空 Hook 引擎：一致性测试不需要 Hook，但协调器构造需要它。 */
  @Bean
  public LifecycleHookEngine lifecycleHookEngine() {
    return new NoopHookEngine();
  }

  /**
   * Profile 索引：手工注册一个只跑 {@code echo_probe} 的 Agent。
   *
   * <p>直接构造 {@code Profile} 而不是走 {@code AgentLoader.deriveProfile}：那个方法不是 public，且这里要验证的是
   * 「长轮次执行」，不是「AGENT.md 解析」——后者已有专门用例。构造参数取生产同一套默认值。
   */
  @Bean
  public ProfileRegistry profileRegistry() {
    ProfileRegistry registry = new ProfileRegistry();
    registry.register(
        new Profile(
            "q05-agent",
            "PRD-Q05 async long-run acceptance agent",
            new Profile.Identity("q05-agent", "You are q05-agent, used to verify async long runs."),
            new Profile.ProviderRef("scripted", "scripted-model", null),
            List.of(EchoProbeTool.NAME),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            new Profile.Settings(10, 20)));
    return registry;
  }

  /** 放开全部权限的授权器（测试直接调用核心服务，不经 HTTP 身份）。 */
  @Bean
  public DefaultAccessAuthorizer accessAuthorizer() {
    return new DefaultAccessAuthorizer(true);
  }

  private static Path workspace() {
    try {
      return Files.createTempDirectory("qualityos-q05-async-support-");
    } catch (IOException error) {
      throw new UncheckedIOException(error);
    }
  }
}
