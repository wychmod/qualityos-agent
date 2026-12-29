package com.qualityos.boot.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.qualityos.core.filechange.FileRollbackService;
import com.qualityos.core.filechange.RollbackReport;
import com.qualityos.core.filechange.TaskWorkspace;
import com.qualityos.core.filechange.TaskWorkspaceContext;
import com.qualityos.core.filechange.TaskWorkspaceStatus;
import com.qualityos.core.filechange.TaskWorkspaceType;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.schema.QaSchemaCatalog;
import com.qualityos.core.security.Principal;
import com.qualityos.core.tool.QualityTool;
import com.qualityos.core.tool.ToolCatalog;
import com.qualityos.core.tool.ToolExecutor;
import com.qualityos.core.tool.ToolResult;
import com.qualityos.core.workflow.WorkflowNodeExecution;
import com.qualityos.core.workflow.WorkflowNodeStatus;
import com.qualityos.core.workflow.WorkflowNodeType;
import com.qualityos.core.workflow.WorkflowRunDetail;
import com.qualityos.core.workflow.WorkflowStartRequest;
import com.qualityos.core.workflow.WorkflowStatus;
import com.qualityos.tool.ToolFailureException;
import com.qualityos.workflow.BuiltinWorkflowCatalog;
import com.qualityos.workflow.DefaultWorkflowEngine;
import com.qualityos.workflow.MemoryWorkflowStore;
import com.qualityos.workflow.WorkflowAgentCall;
import com.qualityos.workflow.WorkflowAgentInvoker;
import com.qualityos.workflow.WorkflowAgentOutcome;
import com.qualityos.workflow.WorkflowDocuments;
import com.qualityos.workflow.WorkflowGraphValidator;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** TC-Q07-02 / TC-Q07-03：真实 git worktree 上的自愈通过与耗尽回滚。 */
class QaWorkflowEndToEndTest {

  private static final String PLAN =
      "{\"title\":\"plan\",\"scope\":[\"diff\"],\"risks\":[{\"id\":\"r1\",\"severity\":\"P2\","
          + "\"description\":\"d\",\"mitigation\":\"m\"}],\"preconditions\":[],"
          + "\"scenarios\":[{\"id\":\"s1\",\"title\":\"t\",\"priority\":\"P1\",\"testType\":\"API\","
          + "\"objective\":\"o\"}]}";
  private static final String CASES =
      "{\"suiteName\":\"suite\",\"cases\":[{\"id\":\"c1\",\"title\":\"t\",\"priority\":\"P1\","
          + "\"preconditions\":[],\"steps\":[{\"stepNo\":1,\"action\":\"a\",\"expectedAssertion\":\"e\"}],"
          + "\"tags\":[]}]}";
  private static final String GATE =
      "{\"verdict\":\"PASS\",\"summary\":\"healed\",\"blockers\":[],\"metrics\":{},\"evidenceRefs\":[]}";

  private final ObjectMapper mapper = new ObjectMapper();

  @TempDir Path temp;

  @Test
  @DisplayName("TC-Q07-02 PR-TestGen 失败后自愈通过，确定性节点没有模型调用")
  void testGenHealsUntilGatePasses() throws Exception {
    Path gate = prepareWorktree();
    RecordingRollback rollback = new RecordingRollback(gate);
    ScriptedAgents agents = new ScriptedAgents(gate, true, rollback.preimages);
    WorkflowRunDetail detail = run("PR-TestGen", gate, agents, rollback);
    assertThat(detail.run().status()).isEqualTo(WorkflowStatus.SUCCEEDED);
    assertThat(detail.run().outputJson()).contains("\"verdict\":\"PASS\"");
    assertThat(Files.readString(gate)).contains("PASS");
    for (WorkflowNodeExecution execution : detail.nodeExecutions()) {
      if (execution.nodeType() != WorkflowNodeType.AGENT_NODE) {
        assertThat(execution.llmCalls()).isZero();
      }
    }
    assertThat(count(detail, "heal", WorkflowNodeStatus.SUCCEEDED)).isEqualTo(1);
  }

  @Test
  @DisplayName("TC-Q07-03 Auto-Heal 耗尽两次后按相反顺序回滚到自愈前字节")
  void autoHealRollsBackInReverse() throws Exception {
    Path gate = prepareWorktree();
    byte[] original = Files.readAllBytes(gate);
    RecordingRollback rollback = new RecordingRollback(gate);
    ScriptedAgents agents = new ScriptedAgents(gate, false, rollback.preimages);
    WorkflowRunDetail detail = run("Auto-Heal", gate, agents, rollback);
    assertThat(detail.run().status()).isEqualTo(WorkflowStatus.FAILED);
    assertThat(agents.healIds).hasSize(2);
    assertThat(rollback.order).containsExactly(agents.healIds.get(1), agents.healIds.get(0));
    assertThat(sha256(Files.readAllBytes(gate))).isEqualTo(sha256(original));
  }

  private WorkflowRunDetail run(
      String name, Path gate, ScriptedAgents agents, RecordingRollback rollback) throws Exception {
    MemoryWorkflowStore store = new MemoryWorkflowStore();
    QualityTool shell = new GitShell(mapper);
    ToolExecutor tools =
        new ToolExecutor(
            catalog(shell),
            (sessionId, toolName, inputJson, resultJson, success, errorMessage, durationMs) -> {});
    try (DefaultWorkflowEngine engine =
        new DefaultWorkflowEngine(
            store,
            new WorkflowDocuments(),
            new WorkflowGraphValidator(profiles(), QaSchemaCatalog.shared()),
            tools,
            agents,
            null,
            rollback,
            null,
            null,
            Clock.systemUTC())) {
      new BuiltinWorkflowCatalog().install(engine, store);
      TaskWorkspace workspace = workspace(gate);
      try (TaskWorkspaceContext.Scope ignored = TaskWorkspaceContext.open(workspace)) {
        return engine.start(
            new WorkflowStartRequest(
                "order", "fat", name, "{}", null, null, null, false, "trc-q07"));
      }
    }
  }

  private Path prepareWorktree() throws Exception {
    Path repo = temp.resolve("repo");
    Path worktree = temp.resolve("wt");
    Files.createDirectories(repo);
    git(repo, "init");
    git(repo, "config", "user.email", "qa@qualityos.local");
    git(repo, "config", "user.name", "qa");
    Files.writeString(repo.resolve("gate.txt"), "FAIL\n");
    git(repo, "add", "gate.txt");
    git(repo, "commit", "-m", "gate");
    git(repo, "worktree", "add", worktree.toAbsolutePath().toString());
    return worktree.resolve("gate.txt");
  }

  private static void git(Path dir, String... args) throws Exception {
    List<String> command = new ArrayList<>();
    command.add("git");
    for (String arg : args) {
      command.add(arg);
    }
    ProcessBuilder builder = new ProcessBuilder(command);
    builder.directory(dir.toFile());
    builder.redirectErrorStream(true);
    builder.environment().put("GIT_TERMINAL_PROMPT", "0");
    Process process = builder.start();
    byte[] output = process.getInputStream().readAllBytes();
    int exit = process.waitFor();
    if (exit != 0) {
      throw new IllegalStateException(new String(output, StandardCharsets.UTF_8));
    }
  }

  private static TaskWorkspace workspace(Path gate) {
    Instant now = Instant.now();
    return new TaskWorkspace(
        "wtq07",
        null,
        null,
        null,
        "qa",
        TaskWorkspaceType.GIT_WORKTREE,
        gate.getParent(),
        null,
        "HEAD",
        "heal",
        TaskWorkspaceStatus.ACTIVE,
        null,
        null,
        now,
        now,
        null);
  }

  private static ProfileRegistry profiles() {
    return new ProfileRegistry() {
      @Override
      public boolean exists(String name) {
        return name != null && name.startsWith("qa-");
      }
    };
  }

  private static ToolCatalog catalog(QualityTool shell) {
    return new ToolCatalog() {
      @Override
      public List<QualityTool> toolsFor(Profile profile) {
        return List.of(shell);
      }

      @Override
      public QualityTool find(String name) {
        if ("shell".equals(name)) {
          return shell;
        }
        return null;
      }
    };
  }

  private static int count(WorkflowRunDetail detail, String nodeId, WorkflowNodeStatus status) {
    int found = 0;
    for (WorkflowNodeExecution execution : detail.nodeExecutions()) {
      if (nodeId.equals(execution.nodeId()) && execution.status() == status) {
        found = found + 1;
      }
    }
    return found;
  }

  private static String sha256(byte[] bytes) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
  }

  private static final class GitShell implements QualityTool {
    private final ObjectMapper mapper;

    private GitShell(ObjectMapper mapper) {
      this.mapper = mapper;
    }

    @Override
    public String getName() {
      return "shell";
    }

    @Override
    public String getDescription() {
      return "git";
    }

    @Override
    public String getInputSchema() {
      return "{}";
    }

    @Override
    public ToolResult execute(JsonNode input) {
      try {
        return run(input);
      } catch (IOException failure) {
        throw new ToolFailureException(failure.getMessage(), false);
      } catch (InterruptedException failure) {
        Thread.currentThread().interrupt();
        throw new ToolFailureException("interrupted", false);
      }
    }

    private ToolResult run(JsonNode input) throws IOException, InterruptedException {
      List<String> command = new ArrayList<>();
      command.add(input.path("executable").asText("git"));
      JsonNode arguments = input.get("arguments");
      if (arguments != null && arguments.isArray()) {
        for (JsonNode argument : arguments) {
          command.add(argument.asText());
        }
      }
      Path root = TaskWorkspaceContext.current().rootPath();
      ProcessBuilder builder = new ProcessBuilder(command);
      builder.directory(root.toFile());
      builder.redirectErrorStream(true);
      builder.environment().put("GIT_TERMINAL_PROMPT", "0");
      Process process = builder.start();
      String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      int exit = process.waitFor();
      ObjectNode payload = mapper.createObjectNode();
      payload.put("exitCode", exit);
      payload.put("stdout", stdout);
      String json = mapper.writeValueAsString(payload);
      if (exit != 0) {
        throw new ToolFailureException("命令退出码 " + exit + ": git\n" + json, false);
      }
      return ToolResult.success(json);
    }
  }

  private static final class ScriptedAgents implements WorkflowAgentInvoker {
    private final Path gate;
    private final boolean passOnHeal;
    private final Map<String, byte[]> preimages;
    private final List<String> healIds = new ArrayList<>();
    private int heals;

    private ScriptedAgents(Path gate, boolean passOnHeal, Map<String, byte[]> preimages) {
      this.gate = gate;
      this.passOnHeal = passOnHeal;
      this.preimages = preimages;
    }

    @Override
    public WorkflowAgentOutcome invoke(WorkflowAgentCall call) {
      String child = "wfc" + healIds.size() + heals;
      call.bindChildRun().accept(child);
      if ("qa-planner".equals(call.agentName())) {
        return ok(child, PLAN);
      }
      if ("qa-generator".equals(call.agentName())) {
        return ok(child, CASES);
      }
      if ("qa-healer".equals(call.agentName())) {
        healIds.add(child);
        heals = heals + 1;
        try {
          preimages.put(child, Files.readAllBytes(gate));
          if (passOnHeal) {
            Files.writeString(gate, "PASS\n");
          } else {
            Files.write(gate, ("junk" + heals).getBytes(StandardCharsets.UTF_8));
          }
        } catch (IOException failure) {
          return new WorkflowAgentOutcome(false, false, null, failure.getMessage(), child, 0, 0, 0);
        }
      }
      return ok(child, GATE);
    }

    private static WorkflowAgentOutcome ok(String child, String json) {
      return new WorkflowAgentOutcome(true, false, json, null, child, 0, 0, 0);
    }
  }

  private static final class RecordingRollback implements FileRollbackService {
    private final Path gate;
    private final Map<String, byte[]> preimages = new ConcurrentHashMap<>();
    private final List<String> order = new ArrayList<>();

    private RecordingRollback(Path gate) {
      this.gate = gate;
    }

    @Override
    public List<com.qualityos.core.filechange.FileChangeRecord> listChanges(
        String runId, Principal principal) {
      return List.of();
    }

    @Override
    public com.qualityos.core.filechange.FileChangePreview preview(
        String runId, Principal principal) {
      return null;
    }

    @Override
    public RollbackReport rollback(String runId, List<String> changeIds, Principal principal) {
      order.add(runId);
      byte[] bytes = preimages.get(runId);
      try {
        if (bytes != null) {
          Files.write(gate, bytes);
        }
      } catch (IOException failure) {
        throw new IllegalStateException(failure);
      }
      return new RollbackReport(
          runId, "rb", principal.id(), Instant.now(), List.of(), List.of(), 1, 0, 0, 0);
    }
  }
}
