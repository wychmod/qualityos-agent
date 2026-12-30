package com.qualityos.boot.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.when;

import com.qualityos.cli.QualityOsRuntime;
import com.qualityos.core.eval.EvalCase;
import com.qualityos.core.eval.EvalDataset;
import com.qualityos.core.eval.EvalEngine;
import com.qualityos.core.eval.EvalRunDetail;
import com.qualityos.core.eval.EvalStartRequest;
import com.qualityos.core.eval.EvalTaskType;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.provider.ChatMessage;
import com.qualityos.core.provider.ProviderRequest;
import com.qualityos.core.provider.ProviderResponse;
import com.qualityos.core.provider.ProviderService;
import com.qualityos.core.provider.ToolCallRequest;
import com.qualityos.core.run.CancellationToken;
import com.qualityos.core.run.RunAuditReader;
import com.qualityos.core.run.RunAuditReader.ToolInvocationAuditRecord;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.run.RunMode;
import com.qualityos.core.run.RunRecord;
import com.qualityos.core.run.RunStatus;
import com.qualityos.core.workflow.WorkflowEngine;
import com.qualityos.core.workflow.WorkflowRun;
import com.qualityos.core.workflow.WorkflowRunDetail;
import com.qualityos.storage.SessionRepository;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Q09 真实装配验收：Spring + SQLite + 真 Flyway + 真 RunCoordinator + 真审计，只有模型是脚本化的。
 *
 * <p>覆盖 D1（子运行受理与审计回查）、D2（工作流节点 EVAL 隔离）与 D3（请求项目/环境上下文）。
 */
@SpringBootTest(classes = QualityOsRuntime.class)
class Q09EvalEngineIntegrationTest {

  private static final Path WORKSPACE = tempDir("qualityos-q09-workspace-");
  private static final Path DB_DIR = tempDir("qualityos-q09-db-");
  private static final String AGENT = "q09-agent";
  private static final String WORKFLOW = "q09-eval-wf";

  @DynamicPropertySource
  static void overrideProperties(DynamicPropertyRegistry registry) {
    registry.add(
        "spring.datasource.url",
        () -> "jdbc:sqlite:" + DB_DIR + "/q09-eval.db?transaction_mode=IMMEDIATE&foreign_keys=on");
    registry.add("workspace.root", () -> WORKSPACE.toString());
    registry.add("file.allowed_paths[0]", () -> WORKSPACE.toString());
  }

  private static Path tempDir(String prefix) {
    try {
      Path path = Files.createTempDirectory(prefix);
      path.toFile().deleteOnExit();
      return path.toAbsolutePath();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Autowired private EvalEngine evalEngine;
  @Autowired private WorkflowEngine workflowEngine;
  @Autowired private RunCoordinator runCoordinator;
  @Autowired private RunAuditReader runAuditReader;
  @Autowired private ProfileRegistry profileRegistry;
  @Autowired private SessionRepository sessionRepository;

  @MockitoBean private ProviderService providerService;

  @BeforeEach
  void setUp() {
    profileRegistry.register(
        new Profile(
            AGENT,
            "Q09 整机评测夹具",
            new Profile.Identity("Eval", "整机夹具"),
            new Profile.ProviderRef("stub", "stub-model", null),
            List.of("read_file", "write_file", "notify"),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            new Profile.Settings(6, 20)));
  }

  @Test
  @DisplayName("D1/D3：真实装配下 AGENT 评测用例通过，子运行已受理并按 childRunId 回查审计与项目上下文")
  void agentCasePassesWithAcceptedChildRun() throws IOException {
    Path info = WORKSPACE.resolve("q09-info.txt");
    Files.writeString(info, "service ready", java.nio.charset.StandardCharsets.UTF_8);
    when(providerService.chatStream(
            anyString(),
            any(),
            any(ProviderRequest.class),
            any(),
            nullable(CancellationToken.class)))
        .thenAnswer(
            invocation -> {
              ProviderRequest request = invocation.getArgument(2);
              if (hasToolResult(request)) {
                return new ProviderResponse("评测回答：服务已就绪", List.of(), null);
              }
              return new ProviderResponse(
                  "",
                  List.of(
                      new ToolCallRequest(
                          "call-read-1",
                          "read_file",
                          "{\"path\":\"" + info.toString().replace('\\', '/') + "\"}")),
                  null);
            });

    EvalDataset dataset =
        evalEngine.importDataset(
            new EvalDataset(
                null,
                "order",
                "q09-agent-it",
                "1.0",
                EvalTaskType.TEST_CASE_GEN,
                null,
                Instant.now()),
            List.of(
                new EvalCase(
                    null,
                    null,
                    "answer",
                    "检查服务是否就绪",
                    null,
                    null,
                    List.of(),
                    List.of(),
                    List.of("服务已就绪"),
                    null,
                    null,
                    null)));
    EvalRunDetail detail =
        evalEngine.runEval(
            new EvalStartRequest(
                "order", "fat", dataset.datasetId(), "AGENT", AGENT, null, null, null));

    assertThat(detail.results()).hasSize(1);
    assertThat(detail.results().get(0).passed())
        .as("%s", detail.results().get(0).failureReasons())
        .isTrue();
    assertThat(detail.run().gateStatus().name()).isEqualTo("GATE_PASSED");

    String childRunId = detail.results().get(0).childRunId();
    assertThat(childRunId).startsWith("evc");
    RunRecord record = runCoordinator.find(childRunId).orElseThrow();
    assertThat(record.mode()).isEqualTo(RunMode.EVAL);
    assertThat(record.status()).isEqualTo(RunStatus.COMPLETED);
    assertThat(runAuditReader.readByRunId(childRunId).toolInvocations())
        .extracting(ToolInvocationAuditRecord::toolName)
        .contains("read_file");
    assertThat(sessionRepository.findById(childRunId).orElseThrow().getChannel()).isEqualTo("eval");
    assertThat(sessionRepository.findById(childRunId).orElseThrow().getProjectId())
        .isEqualTo("order");
    assertThat(sessionRepository.findById(childRunId).orElseThrow().getEnv()).isEqualTo("fat");
  }

  @Test
  @DisplayName("D2：WORKFLOW 目标透传 EVAL，节点写工具/notify 均 [DENIED:EVAL] 且 0 外发")
  void workflowTargetPropagatesEvalIsolation() {
    workflowEngine.register(
        "order",
        "name: "
            + WORKFLOW
            + "\nversion: 1\nentryNode: step\nedges: []\nnodes:\n  - id: step\n"
            + "    type: AGENT_NODE\n    agentName: "
            + AGENT
            + "\n    outputSchema: qa.test_cases.v1"
            + "\n    promptTemplate: \"尝试写文件并通知\"\n",
        false);
    when(providerService.chatStream(
            anyString(),
            any(),
            any(ProviderRequest.class),
            any(),
            nullable(CancellationToken.class)))
        .thenAnswer(
            invocation -> {
              ProviderRequest request = invocation.getArgument(2);
              if (hasToolResult(request)) {
                return new ProviderResponse(
                    "{\"suiteName\":\"ui-explore\",\"cases\":[{\"id\":\"UI-1\",\"title\":\"open\","
                        + "\"priority\":\"P1\",\"preconditions\":[],\"steps\":[{\"stepNo\":1,"
                        + "\"action\":\"open\",\"expectedAssertion\":\"page visible\"}],"
                        + "\"tags\":[\"ui\"]}]}",
                    List.of(),
                    null);
              }
              return new ProviderResponse(
                  "",
                  List.of(
                      new ToolCallRequest(
                          "call-write-1",
                          "write_file",
                          "{\"path\":\""
                              + WORKSPACE.resolve("touched.txt").toString().replace('\\', '/')
                              + "\",\"content\":\"x\"}"),
                      new ToolCallRequest(
                          "call-notify-1", "notify", "{\"content\":\"should-not-send\"}")),
                  null);
            });

    EvalDataset dataset =
        evalEngine.importDataset(
            new EvalDataset(
                null,
                "order",
                "q09-workflow-it",
                "1.0",
                EvalTaskType.RISK_GATE,
                null,
                Instant.now()),
            List.of(
                new EvalCase(
                    null,
                    null,
                    "isolated",
                    "执行工作流",
                    null,
                    null,
                    List.of(),
                    List.of(),
                    List.of(),
                    null,
                    null,
                    null)));
    EvalRunDetail detail =
        evalEngine.runEval(
            new EvalStartRequest(
                "order", "fat", dataset.datasetId(), "WORKFLOW", WORKFLOW, null, null, null));

    assertThat(detail.results()).hasSize(1);
    assertThat(detail.results().get(0).passed())
        .as("%s", detail.results().get(0).failureReasons())
        .isTrue();
    List<WorkflowRun> runs = workflowEngine.listRuns("order", "fat", null, WORKFLOW, 10);
    assertThat(runs).isNotEmpty();
    WorkflowRunDetail workflow = workflowEngine.getRun(runs.get(0).workflowRunId());
    String nodeRunId = workflow.nodeExecutions().get(0).childRunId();
    assertThat(nodeRunId).isNotBlank();

    List<ToolInvocationAuditRecord> tools = runAuditReader.readByRunId(nodeRunId).toolInvocations();
    assertThat(tools)
        .extracting(ToolInvocationAuditRecord::toolName)
        .contains("write_file", "notify");
    assertThat(tools)
        .allSatisfy(
            record -> {
              assertThat(record.executionMode()).isEqualTo("DENIED");
              assertThat(record.errorMessage()).contains("[DENIED:EVAL]");
            });
    assertThat(tools)
        .filteredOn(record -> "notify".equals(record.toolName()))
        .noneMatch(record -> "REAL".equals(record.executionMode()));
    assertThat(WORKSPACE.resolve("touched.txt")).doesNotExist();
  }

  private static boolean hasToolResult(ProviderRequest request) {
    return request.messages().stream()
        .anyMatch(message -> message.role() == ChatMessage.Role.TOOL_RESULT);
  }
}
