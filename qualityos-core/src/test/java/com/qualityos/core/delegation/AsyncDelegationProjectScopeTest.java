package com.qualityos.core.delegation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.qualityos.core.agent.AgentService;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.profile.ProfileContext;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.provider.Usage;
import com.qualityos.core.run.RunAuditReader;
import com.qualityos.core.run.RunContext;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.run.RunEventBus;
import com.qualityos.core.run.RunMode;
import com.qualityos.core.security.AccessAuthorizer;
import com.qualityos.core.security.SensitiveDataSanitizer;
import com.qualityos.core.security.SessionVisibility;
import com.qualityos.core.session.Session;
import com.qualityos.core.session.SessionManager;
import com.qualityos.core.tool.QualityTool;
import com.qualityos.core.tool.ToolCatalog;
import com.qualityos.core.tool.ToolExecutionAttributes;
import com.qualityos.core.tool.ToolResult;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * TC-Q02-07：异步委派子运行必须继承父运行的 {@link ProjectContext}。
 *
 * <p>PRD-Q02 FR-Q02-03 要求 {@code ProjectContext} 在「子 Agent 委派（023）」中 100% 透传。同步委派在派发线程里 {@code
 * RuntimeContextSnapshot} 显式安装；异步委派把整段结算挪到 {@code Thread.ofVirtual().start(...)} 的新线程后， 该线程的
 * ThreadLocal 天然为空。若此时才抓快照，子运行就会静默落回 {@code default/local} —— 审计打错项目、沙箱与 MCP
 * 作用域判定也按错误项目求值，属于越权落库的最小复现。
 */
class AsyncDelegationProjectScopeTest {

  private static final String PARENT_SESSION_ID = "web:u1:agent";
  private static final String PROFILE = "agent";
  private static final ProjectContext PARENT_SCOPE = new ProjectContext("order", "fat");

  private final MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
  private final MemoryRunStore runStore = new MemoryRunStore();
  private final RunEventBus bus = new RunEventBus(64);
  private final RunCoordinator coordinator =
      new RunCoordinator(
          runStore,
          bus,
          clock,
          Duration.ofSeconds(60),
          new SensitiveDataSanitizer(List.of()),
          false);
  private final MemoryWorkOrderStore workOrders = new MemoryWorkOrderStore();
  private final FakeToolCatalog catalog = new FakeToolCatalog();
  private final ProfileRegistry registry = new ProfileRegistry();
  private final ConcurrentMap<String, Session> sessions = new ConcurrentHashMap<>();
  private final AtomicReference<ProjectContext> childSessionScope = new AtomicReference<>();
  private final AtomicReference<ProjectContext> childRunScope = new AtomicReference<>();
  private final CountDownLatch childCompleted = new CountDownLatch(1);

  private DelegationService service;

  @BeforeEach
  void setUp() {
    registry.register(agentProfile(PROFILE, Set.of("read_file", "grep")));
    sessions.put(
        PARENT_SESSION_ID,
        Session.rehydrate(
            PARENT_SESSION_ID,
            PROFILE,
            "web",
            "u1",
            "active",
            clock.instant(),
            clock.instant(),
            List.of(),
            "u1",
            SessionVisibility.PROTECTED,
            0L,
            PARENT_SCOPE.projectId(),
            PARENT_SCOPE.env()));

    SessionManager sessionManager = mock(SessionManager.class);
    when(sessionManager.get(anyString()))
        .thenAnswer(invocation -> Optional.ofNullable(sessions.get(invocation.getArgument(0))));
    when(sessionManager.createChildSession(
            anyString(), anyString(), anyString(), anyString(), any(), any()))
        .thenAnswer(
            invocation -> {
              String channel = invocation.getArgument(0);
              String userId = invocation.getArgument(1);
              String target = invocation.getArgument(2);
              String workOrderId = invocation.getArgument(3);
              String id = SessionManager.childSessionId(channel, userId, target, workOrderId);
              // 真实 JpaSessionManager.createChildSession 在 newActiveRow 里读当前线程 ProjectContext 打标；
              // 桩如实复刻这一点，才能看出上下文在哪一步丢失。
              ProjectContext current = ProjectContextHolder.current();
              childSessionScope.set(current);
              Session child = new Session(id, target, channel, userId);
              Session stored =
                  Session.rehydrate(
                      child.id(),
                      child.profileName(),
                      child.channel(),
                      child.userId(),
                      "active",
                      clock.instant(),
                      clock.instant(),
                      List.of(),
                      "u1",
                      SessionVisibility.PROTECTED,
                      0L,
                      current.projectId(),
                      current.env());
              sessions.put(id, stored);
              return stored;
            });

    AgentService agentService = mock(AgentService.class);
    when(agentService.process(any(), anyString()))
        .thenAnswer(
            invocation -> {
              try {
                childRunScope.set(ProjectContextHolder.current());
                RunContext context = RunContext.current();
                coordinator.markRunning(context.runId());
                coordinator.complete(context.runId());
                return "ok";
              } finally {
                childCompleted.countDown();
              }
            });

    DelegationSettings settings =
        new DelegationSettings(true, 2, 8, 2, 16, 1024, true, true, 60_000L, false);
    service =
        new DefaultDelegationServiceImpl(
            registry,
            sessionManager,
            agentService,
            coordinator,
            workOrders,
            catalog,
            settings,
            new DelegationQuotaManager(
                settings.maxConcurrentPerParent(), settings.maxConcurrentGlobal()),
            runId ->
                new RunAuditReader.RunAuditSnapshot(
                    runId,
                    List.of(
                        new RunAuditReader.LlmCallAuditRecord(
                            1L,
                            "child-session",
                            runId,
                            true,
                            1,
                            "mock",
                            "mock-model",
                            new Usage(10, 5, 15, null, null),
                            "trace-1",
                            true,
                            null,
                            12L,
                            Instant.parse("2026-01-01T00:00:00Z"))),
                    List.of()),
            authorizer(),
            null,
            new SensitiveDataSanitizer(List.of()),
            clock);
  }

  @AfterEach
  void tearDown() {
    ProjectContextHolder.clear();
    coordinator.close();
  }

  @Test
  @DisplayName("TC-Q02-07 异步派工：子会话建行与子运行线程都必须继承父运行 (order, fat)")
  void asyncChildInheritsParentProjectScope() throws Exception {
    WorkOrderOutcome outcome;
    try (ProjectContextHolder.Scope projectScope = ProjectContextHolder.open(PARENT_SCOPE);
        RunContext.Scope runScope = openParentRun("run-async-scope");
        ProfileScope profileScope = openProfile(PROFILE)) {
      outcome =
          service.dispatch(
              new WorkOrderRequest(
                  "key-async-scope",
                  null,
                  DelegationMode.ASYNC,
                  "异步检索",
                  "检索资料",
                  Map.of(),
                  Set.of("read_file"),
                  15_000L));
      assertThat(outcome.workOrder().status()).isEqualTo(WorkOrderStatus.RUNNING);
    }
    assertThat(childCompleted.await(10, TimeUnit.SECONDS)).as("异步子运行应在 10 秒内完成").isTrue();

    assertThat(childSessionScope.get()).as("子会话建行必须按父作用域打标").isEqualTo(PARENT_SCOPE);
    assertThat(childRunScope.get())
        .as("异步子运行线程必须继承父运行 ProjectContext（默认回落 default/local 即为缺陷）")
        .isEqualTo(PARENT_SCOPE);
  }

  private RunContext.Scope openParentRun(String runId) {
    String actual =
        coordinator.accept(
            new RunCoordinator.Request(
                PARENT_SESSION_ID,
                PROFILE,
                "web_stream",
                RunMode.NORMAL,
                "u1",
                "trace-1",
                Duration.ofSeconds(60),
                null,
                true,
                Duration.ofSeconds(30),
                null),
            runId);
    coordinator.markRunning(actual);
    return RunContext.open(coordinator.context(actual));
  }

  private ProfileScope openProfile(String name) {
    return new ProfileScope(registry.get(name));
  }

  private static AccessAuthorizer authorizer() {
    AccessAuthorizer authorizer = mock(AccessAuthorizer.class);
    when(authorizer.requireAuthenticated(any())).thenAnswer(call -> call.getArgument(0));
    return authorizer;
  }

  private static Profile agentProfile(String name, Set<String> delegatable) {
    return new Profile(
        name,
        "测试 Agent",
        null,
        new Profile.ProviderRef("mock", "mock-model", null),
        List.of(
            "read_file",
            "write_file",
            "grep",
            "ask_user",
            Profile.TOOL_DELEGATE_TASK,
            Profile.TOOL_QUERY_WORK_ORDER),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(5, 20),
        Profile.ToolDiscoveryConfig.DISABLED,
        new Profile.DelegationConfig(true, null, true, delegatable, List.of(), 2, true));
  }

  private static final class ProfileScope implements AutoCloseable {
    private final Profile previous;

    private ProfileScope(Profile profile) {
      this.previous = ProfileContext.replace(profile);
    }

    @Override
    public void close() {
      ProfileContext.restore(previous);
    }
  }

  private static final class MutableClock extends Clock {
    private final Instant now;

    private MutableClock(Instant now) {
      this.now = now;
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  private static final class FakeToolCatalog implements ToolCatalog {
    private final Map<String, QualityTool> tools = new ConcurrentHashMap<>();

    private FakeToolCatalog() {
      register("read_file", ToolExecutionAttributes.READ_ONLY_PARALLEL);
      register("grep", ToolExecutionAttributes.READ_ONLY_PARALLEL);
      register("write_file", ToolExecutionAttributes.WRITE_SERIAL);
      register("ask_user", ToolExecutionAttributes.WRITE_SERIAL);
      register(Profile.TOOL_DELEGATE_TASK, ToolExecutionAttributes.WRITE_SERIAL);
      register(Profile.TOOL_QUERY_WORK_ORDER, ToolExecutionAttributes.READ_ONLY_PARALLEL);
    }

    private void register(String name, ToolExecutionAttributes attributes) {
      tools.put(
          name,
          new QualityTool() {
            @Override
            public String getName() {
              return name;
            }

            @Override
            public String getDescription() {
              return name;
            }

            @Override
            public String getInputSchema() {
              return "{}";
            }

            @Override
            public ToolExecutionAttributes executionAttributes() {
              return attributes;
            }

            @Override
            public ToolResult execute(com.fasterxml.jackson.databind.JsonNode input) {
              return ToolResult.success("ok");
            }
          });
    }

    @Override
    public List<QualityTool> toolsFor(Profile profile) {
      List<QualityTool> result = new ArrayList<>();
      for (String name : profile.allDeclaredTools()) {
        QualityTool tool = tools.get(name);
        if (tool != null) {
          result.add(tool);
        }
      }
      return List.copyOf(result);
    }

    @Override
    public QualityTool find(String name) {
      return tools.get(name);
    }
  }
}
