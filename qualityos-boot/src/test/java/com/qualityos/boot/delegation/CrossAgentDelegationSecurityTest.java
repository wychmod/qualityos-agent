package com.qualityos.boot.delegation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.qualityos.core.delegation.DelegationConflictException;
import com.qualityos.core.delegation.DelegationMode;
import com.qualityos.core.delegation.DelegationRejectionReason;
import com.qualityos.core.delegation.DelegationSettings;
import com.qualityos.core.delegation.WorkOrderOutcome;
import com.qualityos.core.delegation.WorkOrderRequest;
import com.qualityos.core.filechange.GitWorktreeOperations;
import com.qualityos.core.filechange.TaskWorkspace;
import com.qualityos.core.filechange.TaskWorkspaceContext;
import com.qualityos.core.filechange.TaskWorkspaceType;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.run.RunContext;
import com.qualityos.core.tool.ToolAuthorizationDecision;
import com.qualityos.core.tool.ToolAuthorizationService;
import com.qualityos.core.tool.ToolDenialReason;
import com.qualityos.core.tool.ToolGrant;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** TC-Q06-04 / TC-Q06-05：跨 Agent 工具交集、工作区隔离、回环与深度。 */
class CrossAgentDelegationSecurityTest {

  private static final String PARENT = "A";
  private static final String CHILD = "B";

  @TempDir Path tempDir;

  private DelegationBootSupport support;

  @AfterEach
  void tearDown() {
    if (support != null) {
      support.close();
    }
  }

  @Test
  @DisplayName("TC-Q06-04 只读父运行把 write_file 挡在调用方交集之外")
  void readOnlyParentDropsWriteTool() {
    support = new DelegationBootSupport(tempDir.resolve("ws"));
    Profile parent =
        DelegationBootSupport.profile(
            PARENT,
            List.of("read_file", "grep"),
            DelegationBootSupport.delegation(
                2,
                false,
                Set.of("read_file", "grep"),
                List.of(rule(CHILD, Set.of("read_file", "write_file")))));
    Profile child =
        DelegationBootSupport.profile(
            CHILD, List.of("read_file", "write_file", "grep"), Profile.DelegationConfig.DISABLED);
    support.install(
        DelegationBootSupport.crossAgentWrite(false), support.directoryWorkspaces(), parent, child);

    try (RunContext.Scope ignored = support.openParent("run-readonly", PARENT);
        DelegationBootSupport.ProfileScope profile = support.openProfile(PARENT)) {
      WorkOrderOutcome outcome =
          support.service.dispatch(
              request(
                  "key-ro", CHILD, Set.of("read_file", "write_file"), DelegationMode.SYNC, null));

      assertThat(outcome.workOrder().grantedTools()).containsExactly("read_file");
      assertThat(outcome.workOrder().grantedTools()).doesNotContain("write_file");
      ToolGrant grant =
          new ToolGrant(
              Set.copyOf(outcome.workOrder().grantedTools()), Set.of(), Set.of(), Set.of());
      ToolAuthorizationDecision decision =
          new ToolAuthorizationService.ToolAuthorizationServiceImpl(support.catalog)
              .authorizeExecution(child, grant, "write_file");
      assertThat(decision.allowed()).isFalse();
      assertThat(decision.reason()).isEqualTo(ToolDenialReason.RUN_GRANT_DENIED);
      assertThat(regularFiles(support.workspaceRoot)).isEmpty();
    }
  }

  @Test
  @DisplayName("TC-Q06-04 跨 Agent 写工单没有 Git 源仓库时拒绝，子运行零次")
  void writeWithoutGitSourceRejected() {
    support = new DelegationBootSupport(tempDir.resolve("ws-missing"));
    installWritePair(false);
    try (RunContext.Scope ignored = support.openParent("run-no-git", PARENT);
        DelegationBootSupport.ProfileScope profile = support.openProfile(PARENT)) {
      assertThatThrownBy(
              () ->
                  support.service.dispatch(
                      request(
                          "key-no-git", CHILD, Set.of("write_file"), DelegationMode.SYNC, null)))
          .isInstanceOf(DelegationConflictException.class)
          .extracting(error -> ((DelegationConflictException) error).reason())
          .isEqualTo(DelegationRejectionReason.WRITE_REQUIRES_TASK_WORKSPACE);
      assertThat(support.childProcessCalls).hasValue(0);
      assertThat(support.workOrders.findByParentRunId("run-no-git")).isEmpty();
    }
  }

  @Test
  @DisplayName("TC-Q06-04 跨 Agent 写入只落在 Git worktree，主工作区不变")
  void writeStaysInsideGitWorktree() throws Exception {
    org.junit.jupiter.api.Assumptions.assumeTrue(
        GitWorktreeOperations.isGitAvailable(Duration.ofSeconds(5)));
    Path repo = initRepository(tempDir.resolve("repo"));
    support = new DelegationBootSupport(tempDir.resolve("worktrees"));
    support.install(
        DelegationBootSupport.crossAgentWrite(false),
        support.gitWorkspaces(repo),
        parentWriter(),
        childWriter());
    support.service.crossAgentGitSource(repo);
    java.util.concurrent.atomic.AtomicReference<TaskWorkspace> seen =
        new java.util.concurrent.atomic.AtomicReference<>();
    support.behavior(
        (harness, runId, context) -> {
          TaskWorkspace current = TaskWorkspaceContext.current();
          seen.set(current);
          Files.writeString(current.rootPath().resolve("child-only.txt"), "child");
          harness.coordinator.complete(runId);
          return "写入完成";
        });

    try (RunContext.Scope ignored = support.openParent("run-git", PARENT);
        DelegationBootSupport.ProfileScope profile = support.openProfile(PARENT)) {
      WorkOrderOutcome outcome =
          support.service.dispatch(
              request("key-git", CHILD, Set.of("write_file"), DelegationMode.SYNC, null));
      TaskWorkspace workspace = seen.get();
      assertThat(workspace).isNotNull();
      assertThat(workspace.type()).isEqualTo(TaskWorkspaceType.GIT_WORKTREE);
      assertThat(workspace.workspaceId()).isEqualTo(outcome.workOrder().workspaceId());
      assertThat(Files.readString(workspace.rootPath().resolve("child-only.txt")))
          .isEqualTo("child");
      assertThat(repo.resolve("child-only.txt")).doesNotExist();
      assertThat(outcome.workOrder().delegationChain()).containsExactly(PARENT, CHILD);
    }
  }

  @Test
  @DisplayName("TC-Q06-05 A→B→A 判为回环，子运行零次")
  void crossAgentCycleDetected() {
    support = new DelegationBootSupport(tempDir.resolve("ws-cycle"));
    Profile parent =
        DelegationBootSupport.profile(
            CHILD,
            List.of("read_file", "grep"),
            DelegationBootSupport.delegation(
                2, false, Set.of("read_file"), List.of(rule(PARENT, Set.of("read_file")))));
    Profile target =
        DelegationBootSupport.profile(
            PARENT, List.of("read_file"), Profile.DelegationConfig.DISABLED);
    support.install(DelegationBootSupport.crossAgentRead(false), null, parent, target);
    try (RunContext.Scope ignored = support.openParent("run-cycle", CHILD);
        DelegationBootSupport.ProfileScope profile = support.openProfile(CHILD)) {
      RunContext.current().delegationChain(List.of(PARENT, CHILD));
      assertThatThrownBy(
              () ->
                  support.service.dispatch(
                      request("key-cycle", PARENT, Set.of("read_file"), DelegationMode.SYNC, null)))
          .isInstanceOf(DelegationConflictException.class)
          .extracting(error -> ((DelegationConflictException) error).reason())
          .isEqualTo(DelegationRejectionReason.CYCLE_DETECTED);
      assertThat(support.childProcessCalls).hasValue(0);
    }
  }

  @Test
  @DisplayName("TC-Q06-05 祖先已达深度上限时拒绝，子运行零次")
  void depthLimitRejectsBeforeChildRuns() {
    support = new DelegationBootSupport(tempDir.resolve("ws-depth"));
    Profile parent =
        DelegationBootSupport.profile(
            PARENT,
            List.of("read_file"),
            DelegationBootSupport.delegation(null, false, Set.of("read_file"), List.of()));
    support.install(DelegationSettings.defaults(), null, parent);
    support.seedAncestor("run-depth", PARENT);
    try (RunContext.Scope ignored = support.openParent("run-depth", PARENT);
        DelegationBootSupport.ProfileScope profile = support.openProfile(PARENT)) {
      assertThatThrownBy(
              () ->
                  support.service.dispatch(
                      request("key-depth", null, Set.of("read_file"), DelegationMode.SYNC, null)))
          .isInstanceOf(DelegationConflictException.class)
          .extracting(error -> ((DelegationConflictException) error).reason())
          .isEqualTo(DelegationRejectionReason.DEPTH_LIMIT_EXCEEDED);
      assertThat(support.childProcessCalls).hasValue(0);
    }
  }

  @Test
  @DisplayName("TC-Q06-05 同 Agent A→A 不是回环，链路记为 [A, A]")
  void sameAgentLoopIsNotACycle() {
    support = new DelegationBootSupport(tempDir.resolve("ws-same"));
    Profile parent =
        DelegationBootSupport.profile(
            PARENT,
            List.of("read_file", "grep"),
            DelegationBootSupport.delegation(null, false, Set.of("read_file", "grep"), List.of()));
    support.install(DelegationSettings.defaults(), null, parent);
    try (RunContext.Scope ignored = support.openParent("run-same", PARENT);
        DelegationBootSupport.ProfileScope profile = support.openProfile(PARENT)) {
      WorkOrderOutcome outcome =
          support.service.dispatch(
              request("key-same", null, Set.of("read_file"), DelegationMode.SYNC, null));
      assertThat(outcome.workOrder().delegationChain()).containsExactly(PARENT, PARENT);
      assertThat(outcome.workOrder().status().name()).isEqualTo("COMPLETED");
    }
  }

  @Test
  @DisplayName("TC-Q06-05 子运行再同 Agent A→A 仍不是回环，链每层只加一项 [A, A] → [A, A, A]")
  void nestedSameAgentLoopStaysBounded() {
    support = new DelegationBootSupport(tempDir.resolve("ws-same-nested"));
    Profile parent =
        DelegationBootSupport.profile(
            PARENT,
            List.of("read_file"),
            DelegationBootSupport.delegation(2, false, Set.of("read_file"), List.of()));
    support.install(
        new DelegationSettings(true, 2, 8, 2, 16, 1024, false, false, 60_000L, false),
        null,
        parent);

    String childRunId;
    try (RunContext.Scope ignored = support.openParent("run-same-root", PARENT);
        DelegationBootSupport.ProfileScope profile = support.openProfile(PARENT)) {
      WorkOrderOutcome first =
          support.service.dispatch(
              request("key-same-1", null, Set.of("read_file"), DelegationMode.SYNC, null));
      assertThat(first.workOrder().delegationChain()).containsExactly(PARENT, PARENT);
      childRunId = first.workOrder().childRunId();
    }

    // 子运行上下文里的链（生产路径由 openChildRun 装入「父链 + 目标」）再派一次同 Agent：链尾已是 A。
    com.qualityos.core.run.RunRecord stored = support.runStore.findById(childRunId).orElseThrow();
    RunContext childContext = rebuilt(stored, List.of(PARENT, PARENT));
    try (RunContext.Scope ignored = RunContext.open(childContext);
        DelegationBootSupport.ProfileScope profile = support.openProfile(PARENT)) {
      WorkOrderOutcome nested =
          support.service.dispatch(
              request("key-same-2", null, Set.of("read_file"), DelegationMode.SYNC, null));
      assertThat(nested.workOrder().delegationChain())
          .as("同 Agent 再委派不判环；链按路径增长，末尾才是本次目标")
          .containsExactly(PARENT, PARENT, PARENT);
    }
  }

  @Test
  @DisplayName("TC-Q06-05 嵌套一层后链是路径 [A, B, C]，不该把父名重复成 [A, B, B, C]")
  void nestedChainDoesNotRepeatParentName() {
    support = new DelegationBootSupport(tempDir.resolve("ws-chain"));
    Profile a =
        DelegationBootSupport.profile(
            PARENT,
            List.of("read_file"),
            DelegationBootSupport.delegation(
                2, false, Set.of("read_file"), List.of(rule(CHILD, Set.of("read_file")))));
    Profile b =
        DelegationBootSupport.profile(
            CHILD,
            List.of("read_file", Profile.TOOL_DELEGATE_TASK),
            DelegationBootSupport.delegation(
                2,
                false,
                Set.of("read_file", Profile.TOOL_DELEGATE_TASK),
                List.of(rule("C", Set.of("read_file")))));
    Profile c =
        DelegationBootSupport.profile("C", List.of("read_file"), Profile.DelegationConfig.DISABLED);
    support.install(DelegationBootSupport.crossAgentRead(false), null, a, b, c);

    String childRunId;
    try (RunContext.Scope ignored = support.openParent("run-chain-root", PARENT);
        DelegationBootSupport.ProfileScope profile = support.openProfile(PARENT)) {
      WorkOrderOutcome first =
          support.service.dispatch(
              request("key-ab", CHILD, Set.of("read_file"), DelegationMode.SYNC, null));
      assertThat(first.workOrder().delegationChain()).containsExactly(PARENT, CHILD);
      childRunId = first.workOrder().childRunId();
    }

    // 子运行上下文里的链（生产路径由 openChildRun 装入）再派一层：父名 = CHILD，目标 = C。
    RunContext childContext = rebuilt(support.runStore.findById(childRunId).orElseThrow());
    try (RunContext.Scope ignored = RunContext.open(childContext);
        DelegationBootSupport.ProfileScope profile = support.openProfile(CHILD)) {
      WorkOrderOutcome nested =
          support.service.dispatch(
              request("key-bc", "C", Set.of("read_file"), DelegationMode.SYNC, null));
      assertThat(nested.workOrder().delegationChain())
          .as("链必须是根→目标的路径，不能重复中间层")
          .containsExactly(PARENT, CHILD, "C");
    }
  }

  private void installWritePair(boolean async) {
    support.install(
        DelegationBootSupport.crossAgentWrite(async),
        support.directoryWorkspaces(),
        parentWriter(),
        childWriter());
  }

  private static Profile parentWriter() {
    return DelegationBootSupport.profile(
        PARENT,
        List.of("read_file", "write_file"),
        DelegationBootSupport.delegation(
            2, false, Set.of("write_file"), List.of(rule(CHILD, Set.of("write_file")))));
  }

  private static Profile childWriter() {
    return DelegationBootSupport.profile(
        CHILD, List.of("read_file", "write_file"), Profile.DelegationConfig.DISABLED);
  }

  /** 由运行行重建子运行上下文，链按生产口径装入「父链 + 目标」。重启（022 / 057）后内存里没有链，正是靠工单行回填。 */
  private static RunContext rebuilt(com.qualityos.core.run.RunRecord stored, List<String> chain) {
    RunContext context = rebuilt(stored);
    context.delegationChain(chain);
    return context;
  }

  private static RunContext rebuilt(com.qualityos.core.run.RunRecord stored) {
    return new RunContext(
        stored.runId(),
        stored.parentRunId(),
        stored.sessionId(),
        stored.entryPoint(),
        com.qualityos.core.run.RunMode.NORMAL,
        stored.deadlineAt(),
        new com.qualityos.core.run.CancellationToken(),
        (type, payload) -> null);
  }

  private static Profile.DelegationTargetRule rule(String name, Set<String> tools) {
    return new Profile.DelegationTargetRule(name, tools, Set.of());
  }

  private static WorkOrderRequest request(
      String key, String target, Set<String> tools, DelegationMode mode, Long budget) {
    return new WorkOrderRequest(key, target, mode, "任务", "写入隔离", Map.of(), tools, budget);
  }

  private static List<Path> regularFiles(Path root) {
    if (!Files.isDirectory(root)) {
      return List.of();
    }
    try (var walk = Files.walk(root)) {
      return walk.filter(Files::isRegularFile).toList();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Path initRepository(Path repo) throws IOException {
    Files.createDirectories(repo);
    git(repo, "init");
    git(repo, "config", "user.email", "qualityos-test@example.com");
    git(repo, "config", "user.name", "qualityos-test");
    git(repo, "config", "commit.gpgsign", "false");
    Files.writeString(repo.resolve("README.md"), "base");
    git(repo, "add", ".");
    git(repo, "commit", "-m", "init");
    return repo.toRealPath();
  }

  private static void git(Path cwd, String... args) {
    List<String> argv = new java.util.ArrayList<>();
    argv.add("git");
    argv.addAll(List.of(args));
    try {
      Process process =
          new ProcessBuilder(argv).directory(cwd.toFile()).redirectErrorStream(true).start();
      String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      boolean finished = process.waitFor(20, TimeUnit.SECONDS);
      if (!finished || process.exitValue() != 0) {
        process.destroyForcibly();
        throw new IllegalStateException(output);
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("git 被中断", e);
    }
  }
}
