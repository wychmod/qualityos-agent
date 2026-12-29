package com.qualityos.boot.delegation;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.qualityos.core.agent.AgentService;
import com.qualityos.core.delegation.DefaultDelegationServiceImpl;
import com.qualityos.core.delegation.DelegationQuotaManager;
import com.qualityos.core.delegation.DelegationSettings;
import com.qualityos.core.delegation.WorkOrder;
import com.qualityos.core.delegation.WorkOrderStatus;
import com.qualityos.core.delegation.WorkOrderStore;
import com.qualityos.core.filechange.DefaultTaskWorkspaceServiceImpl;
import com.qualityos.core.filechange.GitWorktreeOptions;
import com.qualityos.core.filechange.TaskWorkspace;
import com.qualityos.core.filechange.TaskWorkspaceStatus;
import com.qualityos.core.filechange.TaskWorkspaceStore;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.profile.ProfileContext;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.run.RunContext;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.run.RunEventBus;
import com.qualityos.core.run.RunMode;
import com.qualityos.core.run.RunRecord;
import com.qualityos.core.run.RunStatus;
import com.qualityos.core.run.RunStore;
import com.qualityos.core.security.DefaultAccessAuthorizer;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalType;
import com.qualityos.core.security.SensitiveDataSanitizer;
import com.qualityos.core.session.Session;
import com.qualityos.core.session.SessionManager;
import com.qualityos.core.tool.QualityTool;
import com.qualityos.core.tool.ToolCatalog;
import com.qualityos.core.tool.ToolExecutionAttributes;
import com.qualityos.core.tool.ToolResult;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Q06 boot 测试夹具。boot 只依赖 core 主产物，不能引用 core 的测试类，所以运行存储、工单存储和工作区存储都内嵌在这里。 */
final class DelegationBootSupport implements AutoCloseable {

  static final String PARENT_SESSION_ID = "web:u1:agent";

  final ProfileRegistry registry = new ProfileRegistry();
  final MemoryRunStore runStore = new MemoryRunStore();
  final MemoryWorkOrderStore workOrders = new MemoryWorkOrderStore();
  final Catalog catalog = new Catalog();
  final AtomicInteger childProcessCalls = new AtomicInteger();
  final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();
  final SessionManager sessionManager = mock(SessionManager.class);
  final RunCoordinator coordinator;
  final Path workspaceRoot;

  private final AgentService agentService = mock(AgentService.class);
  private final AtomicReference<ChildBehavior> behavior =
      new AtomicReference<>(
          (support, runId, context) -> {
            support.coordinator.complete(runId);
            return "ok";
          });

  DefaultDelegationServiceImpl service;

  DelegationBootSupport(Path workspaceRoot) {
    this.workspaceRoot = workspaceRoot;
    this.coordinator =
        new RunCoordinator(
            runStore,
            new RunEventBus(64),
            Clock.systemUTC(),
            Duration.ofSeconds(60),
            new SensitiveDataSanitizer(List.of()),
            false);
    sessions.put(PARENT_SESSION_ID, new Session(PARENT_SESSION_ID, "agent", "web", "u1"));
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
              Session child = new Session(id, target, channel, userId);
              sessions.put(id, child);
              return child;
            });
    when(agentService.process(any(), anyString()))
        .thenAnswer(
            invocation -> {
              childProcessCalls.incrementAndGet();
              RunContext context = RunContext.current();
              String runId = context.runId();
              coordinator.markRunning(runId);
              return behavior.get().run(this, runId, context);
            });
  }

  void install(
      DelegationSettings settings, TaskWorkspaceServiceHandle workspaces, Profile... profiles) {
    for (Profile profile : profiles) {
      registry.register(profile);
    }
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
                new com.qualityos.core.run.RunAuditReader.RunAuditSnapshot(
                    runId, List.of(), List.of()),
            mockAuthorizer(),
            null,
            new SensitiveDataSanitizer(List.of()),
            Clock.systemUTC(),
            workspaces == null ? null : workspaces.service);
  }

  void behavior(ChildBehavior next) {
    behavior.set(next);
  }

  RunContext.Scope openParent(String runId, String profileName) {
    sessions.put(PARENT_SESSION_ID, new Session(PARENT_SESSION_ID, profileName, "web", "u1"));
    String actual =
        coordinator.accept(
            new RunCoordinator.Request(
                PARENT_SESSION_ID,
                profileName,
                "web_stream",
                RunMode.NORMAL,
                "u1",
                "trace-parent",
                Duration.ofSeconds(60),
                null,
                true,
                Duration.ofSeconds(30),
                null),
            runId);
    coordinator.markRunning(actual);
    return RunContext.open(coordinator.context(actual));
  }

  ProfileScope openProfile(String name) {
    return new ProfileScope(registry.get(name));
  }

  void seedAncestor(String childRunId, String profileName) {
    Instant now = Instant.parse("2026-01-01T00:00:00Z");
    workOrders.createOrGetExisting(
        new WorkOrder(
            "wo_depth_seed_00000000000000000001",
            "ancestor-run",
            PARENT_SESSION_ID,
            childRunId,
            "web:u1:agent:wo-seed",
            "seed-key",
            "fp-seed",
            "root",
            profileName,
            com.qualityos.core.delegation.DelegationMode.SYNC,
            1,
            "u1",
            "trace-seed",
            "祖先",
            "{}",
            List.of("read_file"),
            null,
            60_000L,
            WorkOrderStatus.RUNNING,
            null,
            null,
            0L,
            null,
            null,
            null,
            now,
            now,
            null,
            now));
  }

  TaskWorkspaceServiceHandle directoryWorkspaces() {
    return new TaskWorkspaceServiceHandle(
        new DefaultTaskWorkspaceServiceImpl(
            new MemoryWorkspaceStore(),
            (workspaceId, excludeRunId) -> List.of(),
            new DefaultAccessAuthorizer(false),
            workspaceRoot,
            GitWorktreeOptions.disabled(),
            Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC)));
  }

  TaskWorkspaceServiceHandle gitWorkspaces(Path repo) {
    return new TaskWorkspaceServiceHandle(
        new DefaultTaskWorkspaceServiceImpl(
            new MemoryWorkspaceStore(),
            (workspaceId, excludeRunId) -> List.of(),
            new DefaultAccessAuthorizer(false),
            workspaceRoot,
            new GitWorktreeOptions(
                true,
                Duration.ofSeconds(30),
                GitWorktreeOptions.DEFAULT_BRANCH_PREFIX,
                List.of(repo.toString())),
            Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC)));
  }

  static DelegationSettings crossAgentWrite(boolean async) {
    return new DelegationSettings(true, 2, 8, 2, 16, 1024, true, async, 60_000L, true);
  }

  static DelegationSettings crossAgentRead(boolean async) {
    return new DelegationSettings(true, 2, 8, 2, 16, 1024, true, async, 60_000L, false);
  }

  static Profile profile(String name, List<String> tools, Profile.DelegationConfig delegation) {
    return new Profile(
        name,
        "测试 Agent",
        null,
        new Profile.ProviderRef("mock", "mock-model", null),
        tools,
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(5, 20),
        Profile.ToolDiscoveryConfig.DISABLED,
        delegation);
  }

  static Profile.DelegationConfig delegation(
      Integer maxDepth,
      boolean allowAsync,
      Set<String> delegatable,
      List<Profile.DelegationTargetRule> targets) {
    return new Profile.DelegationConfig(
        true, null, false, delegatable, targets, maxDepth, allowAsync);
  }

  static Principal principal() {
    return new Principal("u1", PrincipalType.USER, Set.of("user"), Set.of());
  }

  @Override
  public void close() {
    coordinator.close();
  }

  private static com.qualityos.core.security.AccessAuthorizer mockAuthorizer() {
    com.qualityos.core.security.AccessAuthorizer authorizer =
        mock(com.qualityos.core.security.AccessAuthorizer.class);
    when(authorizer.requireAuthenticated(any())).thenAnswer(call -> call.getArgument(0));
    return authorizer;
  }

  @FunctionalInterface
  interface ChildBehavior {
    String run(DelegationBootSupport support, String runId, RunContext context) throws Exception;
  }

  static final class ProfileScope implements AutoCloseable {
    private final Profile previous;

    private ProfileScope(Profile profile) {
      this.previous = ProfileContext.replace(profile);
    }

    @Override
    public void close() {
      ProfileContext.restore(previous);
    }
  }

  static final class TaskWorkspaceServiceHandle {
    final com.qualityos.core.filechange.TaskWorkspaceService service;

    private TaskWorkspaceServiceHandle(com.qualityos.core.filechange.TaskWorkspaceService service) {
      this.service = service;
    }
  }

  static final class Catalog implements ToolCatalog {
    private final Map<String, QualityTool> tools = new ConcurrentHashMap<>();

    Catalog() {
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

  static final class MemoryRunStore implements RunStore {
    private final Map<String, RunRecord> records = new ConcurrentHashMap<>();

    @Override
    public void insert(RunRecord record) {
      records.put(record.runId(), record);
    }

    @Override
    public Optional<RunRecord> findById(String runId) {
      return Optional.ofNullable(records.get(runId));
    }

    @Override
    public boolean markRunning(String runId, Instant startedAt) {
      RunRecord current = records.get(runId);
      if (current == null || current.status() != RunStatus.ACCEPTED) {
        return false;
      }
      records.put(
          runId, copy(current, RunStatus.RUNNING, startedAt, null, null, current.lastSeq()));
      return true;
    }

    @Override
    public boolean transitionToTerminal(
        String runId,
        RunStatus terminalStatus,
        String terminalReason,
        String errorMessage,
        boolean partialOutputIncomplete,
        long lastSeq,
        Instant finishedAt) {
      RunRecord current = records.get(runId);
      if (current == null || current.status().isTerminal()) {
        return false;
      }
      records.put(
          runId,
          new RunRecord(
              current.runId(),
              current.sessionId(),
              current.parentRunId(),
              current.profileName(),
              current.entryPoint(),
              current.mode(),
              current.ownerPrincipalId(),
              current.traceId(),
              terminalStatus,
              terminalReason,
              errorMessage,
              partialOutputIncomplete,
              lastSeq,
              current.acceptedAt(),
              current.startedAt(),
              current.deadlineAt(),
              finishedAt,
              finishedAt,
              current.waitingRequestId(),
              current.suspendedStateJson()));
      return true;
    }

    @Override
    public void noteProgress(String runId, long lastSeq, boolean partialOutputIncomplete) {
      // 测试不追踪水位。
    }

    @Override
    public int reconcileOrphanedRuns(Instant now, String terminalReason, String errorMessage) {
      return 0;
    }

    private static RunRecord copy(
        RunRecord current,
        RunStatus status,
        Instant startedAt,
        Instant finishedAt,
        String reason,
        long lastSeq) {
      return new RunRecord(
          current.runId(),
          current.sessionId(),
          current.parentRunId(),
          current.profileName(),
          current.entryPoint(),
          current.mode(),
          current.ownerPrincipalId(),
          current.traceId(),
          status,
          reason,
          current.errorMessage(),
          current.partialOutputIncomplete(),
          lastSeq,
          current.acceptedAt(),
          startedAt == null ? current.startedAt() : startedAt,
          current.deadlineAt(),
          finishedAt,
          current.updatedAt(),
          current.waitingRequestId(),
          current.suspendedStateJson());
    }
  }

  static final class MemoryWorkOrderStore implements WorkOrderStore {
    private final Map<String, WorkOrder> rows = new ConcurrentHashMap<>();

    @Override
    public CreateResult createOrGetExisting(WorkOrder candidate) {
      for (WorkOrder existing : rows.values()) {
        if (existing.parentRunId().equals(candidate.parentRunId())
            && existing.idempotencyKey().equals(candidate.idempotencyKey())) {
          return new CreateResult(existing, false);
        }
      }
      WorkOrder previous = rows.putIfAbsent(candidate.workOrderId(), candidate);
      if (previous != null) {
        return new CreateResult(previous, false);
      }
      return new CreateResult(candidate, true);
    }

    @Override
    public Optional<WorkOrder> findById(String workOrderId) {
      return Optional.ofNullable(rows.get(workOrderId));
    }

    @Override
    public Optional<WorkOrder> findByChildRunId(String childRunId) {
      return rows.values().stream().filter(row -> row.childRunId().equals(childRunId)).findFirst();
    }

    @Override
    public List<WorkOrder> findByParentRunId(String parentRunId) {
      List<WorkOrder> result = new ArrayList<>();
      for (WorkOrder row : rows.values()) {
        if (row.parentRunId().equals(parentRunId)) {
          result.add(row);
        }
      }
      result.sort((left, right) -> left.createdAt().compareTo(right.createdAt()));
      return List.copyOf(result);
    }

    @Override
    public int countByParentRunId(String parentRunId) {
      return findByParentRunId(parentRunId).size();
    }

    @Override
    public int countActiveByParentRunId(String parentRunId) {
      int count = 0;
      for (WorkOrder row : findByParentRunId(parentRunId)) {
        if (!row.status().isTerminal()) {
          count++;
        }
      }
      return count;
    }

    @Override
    public List<WorkOrder> findByParentSessionId(String parentSessionId) {
      List<WorkOrder> result = new ArrayList<>();
      for (WorkOrder row : rows.values()) {
        if (row.parentSessionId().equals(parentSessionId)) {
          result.add(row);
        }
      }
      result.sort((left, right) -> right.createdAt().compareTo(left.createdAt()));
      return List.copyOf(result);
    }

    @Override
    public List<WorkOrder> findByChildSessionId(String childSessionId) {
      List<WorkOrder> result = new ArrayList<>();
      for (WorkOrder row : rows.values()) {
        if (row.childSessionId().equals(childSessionId)) {
          result.add(row);
        }
      }
      return List.copyOf(result);
    }

    @Override
    public List<WorkOrder> findByTraceId(String traceId) {
      if (traceId == null || traceId.isBlank()) {
        return List.of();
      }
      List<WorkOrder> result = new ArrayList<>();
      for (WorkOrder row : rows.values()) {
        if (traceId.equals(row.traceId())) {
          result.add(row);
        }
      }
      result.sort((left, right) -> left.createdAt().compareTo(right.createdAt()));
      return List.copyOf(result);
    }

    @Override
    public boolean markRunning(String workOrderId, Instant startedAt, Instant updatedAt) {
      return cas(
          workOrderId, WorkOrderStatus.CREATED, WorkOrderStatus.RUNNING, startedAt, updatedAt);
    }

    @Override
    public boolean markWaitingInput(String workOrderId, long activeDurationMs, Instant updatedAt) {
      return cas(
          workOrderId, WorkOrderStatus.RUNNING, WorkOrderStatus.WAITING_INPUT, null, updatedAt);
    }

    @Override
    public boolean resumeRunning(String workOrderId, Instant updatedAt) {
      return cas(
          workOrderId, WorkOrderStatus.WAITING_INPUT, WorkOrderStatus.RUNNING, null, updatedAt);
    }

    @Override
    public boolean transitionToTerminal(
        String workOrderId,
        WorkOrderStatus terminalStatus,
        String resultSummary,
        String errorMessage,
        long activeDurationMs,
        Integer promptTokens,
        Integer completionTokens,
        Integer totalTokens,
        Instant finishedAt) {
      WorkOrder current = rows.get(workOrderId);
      if (current == null || current.status().isTerminal()) {
        return false;
      }
      rows.put(
          workOrderId,
          new WorkOrder(
              current.workOrderId(),
              current.parentRunId(),
              current.parentSessionId(),
              current.childRunId(),
              current.childSessionId(),
              current.idempotencyKey(),
              current.requestFingerprint(),
              current.parentProfileName(),
              current.targetProfileName(),
              current.mode(),
              current.depth(),
              current.ownerPrincipalId(),
              current.traceId(),
              current.taskTitle(),
              current.taskInputJson(),
              current.grantedTools(),
              current.workspaceId(),
              current.budgetMs(),
              terminalStatus,
              resultSummary,
              errorMessage,
              activeDurationMs,
              promptTokens,
              completionTokens,
              totalTokens,
              current.createdAt(),
              current.startedAt(),
              finishedAt,
              finishedAt,
              current.sourceWorkOrderId(),
              current.delegationChain(),
              current.executionBackend()));
      return true;
    }

    private boolean cas(
        String workOrderId,
        WorkOrderStatus expected,
        WorkOrderStatus next,
        Instant startedAt,
        Instant updatedAt) {
      WorkOrder current = rows.get(workOrderId);
      if (current == null || current.status() != expected) {
        return false;
      }
      rows.put(
          workOrderId,
          new WorkOrder(
              current.workOrderId(),
              current.parentRunId(),
              current.parentSessionId(),
              current.childRunId(),
              current.childSessionId(),
              current.idempotencyKey(),
              current.requestFingerprint(),
              current.parentProfileName(),
              current.targetProfileName(),
              current.mode(),
              current.depth(),
              current.ownerPrincipalId(),
              current.traceId(),
              current.taskTitle(),
              current.taskInputJson(),
              current.grantedTools(),
              current.workspaceId(),
              current.budgetMs(),
              next,
              current.resultSummary(),
              current.errorMessage(),
              current.activeDurationMs(),
              current.promptTokens(),
              current.completionTokens(),
              current.totalTokens(),
              current.createdAt(),
              startedAt == null ? current.startedAt() : startedAt,
              current.finishedAt(),
              updatedAt,
              current.sourceWorkOrderId(),
              current.delegationChain(),
              current.executionBackend()));
      return true;
    }
  }

  static final class MemoryWorkspaceStore implements TaskWorkspaceStore {
    private final Map<String, TaskWorkspace> byId = new ConcurrentHashMap<>();

    @Override
    public void insert(TaskWorkspace workspace) {
      byId.put(workspace.workspaceId(), workspace);
    }

    @Override
    public Optional<TaskWorkspace> findById(String workspaceId) {
      return Optional.ofNullable(byId.get(workspaceId));
    }

    @Override
    public Optional<TaskWorkspace> findActiveByRootPath(String normalizedRootPath) {
      return byId.values().stream()
          .filter(workspace -> workspace.status() == TaskWorkspaceStatus.ACTIVE)
          .filter(
              workspace ->
                  com.qualityos.core.filechange.FilePaths.normalize(workspace.rootPath())
                      .equals(normalizedRootPath))
          .findFirst();
    }

    @Override
    public Optional<TaskWorkspace> findActiveByRunId(String runId) {
      if (runId == null || runId.isBlank()) {
        return Optional.empty();
      }
      return byId.values().stream()
          .filter(workspace -> workspace.status() == TaskWorkspaceStatus.ACTIVE)
          .filter(workspace -> runId.equals(workspace.runId()))
          .findFirst();
    }

    @Override
    public void updateStatus(
        String workspaceId,
        TaskWorkspaceStatus status,
        String cleanupReason,
        String cleanedBy,
        Instant cleanedAt) {
      TaskWorkspace current = byId.get(workspaceId);
      if (current == null) {
        return;
      }
      byId.put(
          workspaceId,
          new TaskWorkspace(
              current.workspaceId(),
              current.workOrderId(),
              current.runId(),
              current.sessionId(),
              current.ownerPrincipalId(),
              current.type(),
              current.rootPath(),
              current.sourceRepoPath(),
              current.baseRef(),
              current.branchName(),
              status,
              cleanupReason,
              cleanedBy,
              current.createdAt(),
              cleanedAt == null ? current.updatedAt() : cleanedAt,
              cleanedAt));
    }
  }
}
