package com.qualityos.cli.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.cli.run.SingleRunOutputWriter;
import com.qualityos.core.agent.AgentService;
import com.qualityos.core.context.ContextLoader;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.prompt.PromptBuilder;
import com.qualityos.core.provider.FinishReason;
import com.qualityos.core.provider.ProviderRequest;
import com.qualityos.core.provider.ProviderResponse;
import com.qualityos.core.provider.ProviderService;
import com.qualityos.core.provider.Usage;
import com.qualityos.core.react.ReActLoop;
import com.qualityos.core.run.CancellationToken;
import com.qualityos.core.run.DefaultSingleRunService;
import com.qualityos.core.run.RunAuditReader;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.run.RunEventBus;
import com.qualityos.core.run.RunRecord;
import com.qualityos.core.run.RunStatus;
import com.qualityos.core.run.RunStore;
import com.qualityos.core.run.SingleRunError;
import com.qualityos.core.run.SingleRunExitCode;
import com.qualityos.core.schema.InvalidSchemaException;
import com.qualityos.core.security.SensitiveDataSanitizer;
import com.qualityos.core.session.Session;
import com.qualityos.core.session.SessionManager;
import com.qualityos.core.tool.ToolExecutor;
import com.qualityos.core.tool.ToolInvocationAuditor;
import com.qualityos.tool.ToolRegistry;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 068 / TC-Q03-06：{@code qos-agent run --schema} 的端到端契约（真实 {@link DefaultSingleRunService} + {@link
 * ReActLoop} + {@link SingleRunOutputWriter}）。
 *
 * <p>只替换最外层两处「不可离线」的边：模型调用换成脚本化 provider，Spring 启动换成直接调用 {@link DefaultSingleRunService#execute}
 * ——这正是 {@code RunCommand} 在无 TTY 下走过的业务链路（阶段 A → 受理 → ReAct → 终态视图 → stdout 序列化）。
 *
 * <p>钉住三条 CI 真的会依赖的性质：
 *
 * <ol>
 *   <li>合规：退出码 {@code 0}，stdout 是纯 JSON，且 {@code structuredOutput} 是<b>对象</b>（{@code
 *       .structuredOutput.verdict} 可直接取值）。
 *   <li>纠偏耗尽：退出码 {@value 5}（{@code STRUCTURED_OUTPUT_INVALID}），终态是 {@code FAILED}，不冒充成功。
 *   <li>阶段 A 非法输入（未知内置名 / 超 64 KiB 文件 / 与 {@code --resume} 组合）：退出码 {@code 2}，且<b>执行器一次都没被调用</b>。
 * </ol>
 */
class RunCommandSchemaTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Duration DEFAULT = Duration.ofSeconds(60);
  private static final Duration MAX = Duration.ofSeconds(3600);
  private static final String AGENT = "qa-gate";

  private static final String VALID_GATE =
      "{\"verdict\":\"PASS\",\"summary\":\"全部通过\",\"blockers\":[],"
          + "\"metrics\":{\"passRate\":1.0},\"evidenceRefs\":[\"junit.xml\"]}";

  private static final String INVALID_GATE =
      "{\"verdict\":\"NOT_A_VERDICT\",\"summary\":\"\",\"blockers\":[]}";

  @TempDir Path workspace;

  private final PrintStream originalOut = System.out;
  private final PrintStream originalErr = System.err;
  private final String originalLogTarget = System.getProperty("QUALITYOS_LOG_TARGET");
  private final String originalUnattended = System.getProperty("qualityos.interaction.unattended");

  private ByteArrayOutputStream stdout;
  private ByteArrayOutputStream stderr;
  private RunCoordinator coordinator;
  private DefaultSingleRunService service;

  @BeforeEach
  void setUp() throws IOException {
    stdout = new ByteArrayOutputStream();
    stderr = new ByteArrayOutputStream();
    System.setOut(new PrintStream(stdout, true, StandardCharsets.UTF_8));
    System.setErr(new PrintStream(stderr, true, StandardCharsets.UTF_8));
    Files.createDirectories(workspace.resolve("agents"));
    Files.createDirectories(workspace.resolve("skills"));
  }

  @AfterEach
  void restore() {
    System.setOut(originalOut);
    System.setErr(originalErr);
    restoreProperty("QUALITYOS_LOG_TARGET", originalLogTarget);
    restoreProperty("qualityos.interaction.unattended", originalUnattended);
  }

  @Test
  @DisplayName(
      "TC-Q03-06：--schema qa.quality_gate.v1 --output json 合规 → 退出码 0 且 structuredOutput.verdict 可解析")
  void validStructuredOutputExitsZeroWithParsedJson() throws Exception {
    ScriptedProvider provider = new ScriptedProvider(VALID_GATE);
    RunCommand command = command(provider);

    assertThat(command.call()).isZero();

    JsonNode json = MAPPER.readTree(stdout.toString(StandardCharsets.UTF_8));
    assertThat(json.get("status").asText()).isEqualTo("COMPLETED");
    assertThat(json.get("exitCode").asInt()).isZero();
    // 关键断言：结构化输出是 JSON 对象而不是转义字符串。
    assertThat(json.get("structuredOutput").isObject()).isTrue();
    assertThat(json.get("structuredOutput").get("verdict").asText()).isEqualTo("PASS");
    // 未声明 Schema 的运行仍是 13 字段；带 Schema 的合规运行在末尾追加第 14 个键。
    assertThat(json.has("structuredOutput")).isTrue();
    assertThat(provider.calls()).isEqualTo(1);
  }

  @Test
  @DisplayName("TC-Q03-06：纠偏耗尽（连续非法）→ 退出码 5、FAILED、STRUCTURED_OUTPUT_INVALID，绝不 COMPLETED")
  void exhaustedRepairExitsWithFive() throws Exception {
    ScriptedProvider provider = new ScriptedProvider(INVALID_GATE);
    RunCommand command = command(provider);

    assertThat(command.call()).isEqualTo(SingleRunExitCode.STRUCTURED_OUTPUT_INVALID.code());

    JsonNode json = MAPPER.readTree(stdout.toString(StandardCharsets.UTF_8));
    assertThat(json.get("status").asText()).isEqualTo("FAILED");
    assertThat(json.get("exitCode").asInt()).isEqualTo(5);
    assertThat(json.get("terminalReason").asText())
        .isEqualTo(SingleRunError.STRUCTURED_OUTPUT_INVALID);
    assertThat(json.get("error").get("code").asText())
        .isEqualTo(SingleRunError.STRUCTURED_OUTPUT_INVALID);
    // 错误消息带最后一次校验的字段路径，脚本无需再查运行事件即可定位问题。
    assertThat(json.get("error").get("message").asText()).contains("$.verdict");
    assertThat(json.has("structuredOutput")).isFalse();
    // 首次非法 + 默认 2 次纠偏 = 3 次模型调用，第 4 次不会再发生。
    assertThat(provider.calls()).isEqualTo(3);
  }

  @Test
  @DisplayName("TC-Q03-04（CLI）：未知内置 Schema 名 → 退出码 2，且执行器零调用")
  void unknownBuiltInSchemaExitsTwoBeforeExecution() {
    RunCommand command = commandThatMustNotRun();

    command.schema = "qa.unknown.v1";

    assertThat(command.call()).isEqualTo(SingleRunExitCode.INPUT_ERROR.code());
    JsonNode json = readStdout();
    assertThat(json.get("status").asText()).isEqualTo("REJECTED");
    assertThat(stderr.toString(StandardCharsets.UTF_8)).contains("qa.unknown.v1");
  }

  @Test
  @DisplayName("TC-Q03-04（CLI）：超过 64 KiB 的 Schema 文件 → 退出码 2，且执行器零调用")
  void oversizedSchemaFileExitsTwoBeforeExecution() throws IOException {
    Path schemaFile = workspace.resolve("oversized.schema.json");
    String filler = "x".repeat(StructuredOutputValidatorLimit.MAX_SCHEMA_BYTES);
    Files.writeString(
        schemaFile,
        "{\"$schema\":\"https://json-schema.org/draft/2020-12/schema\",\"type\":\"object\","
            + "\"properties\":{\"pad\":{\"const\":\""
            + filler
            + "\"}}}",
        StandardCharsets.UTF_8);

    RunCommand command = commandThatMustNotRun();
    command.schema = schemaFile.toString();

    assertThat(command.call()).isEqualTo(SingleRunExitCode.INPUT_ERROR.code());
    assertThat(readStdout().get("status").asText()).isEqualTo("REJECTED");
    assertThat(stderr.toString(StandardCharsets.UTF_8)).contains("字节上限");
  }

  @Test
  @DisplayName("外部 $ref 的 Schema 文件 → 退出码 2，且执行器零调用")
  void externalRefSchemaFileExitsTwoBeforeExecution() throws IOException {
    Path schemaFile = workspace.resolve("external.schema.json");
    Files.writeString(
        schemaFile,
        "{\"$schema\":\"https://json-schema.org/draft/2020-12/schema\","
            + "\"$ref\":\"https://evil.example/schema.json\"}",
        StandardCharsets.UTF_8);

    RunCommand command = commandThatMustNotRun();
    command.schema = schemaFile.toString();

    assertThat(command.call()).isEqualTo(SingleRunExitCode.INPUT_ERROR.code());
    assertThat(readStdout().get("status").asText()).isEqualTo("REJECTED");
  }

  @Test
  @DisplayName("TC-Q03-04（CLI）：不消耗实例的 $ref 环在阶段 A 即退出码 2，且执行器零调用")
  void cyclicRefSchemaExitsTwoBeforeExecution() throws IOException {
    // {"$ref":"#"} 语法 / 方言 / 元 Schema 全合法，但校验任意输出都会无限递归。
    // 修复前它通过阶段 A、在终态校验时抛 StackOverflowError（CLI 进程直接崩，而不是可读的退出码 5）。
    Path schemaFile = workspace.resolve("cyclic.schema.json");
    Files.writeString(
        schemaFile,
        "{\"$schema\":\"https://json-schema.org/draft/2020-12/schema\",\"$ref\":\"#\"}",
        StandardCharsets.UTF_8);

    RunCommand command = commandThatMustNotRun();
    command.schema = schemaFile.toString();

    assertThat(command.call()).isEqualTo(SingleRunExitCode.INPUT_ERROR.code());
    assertThat(readStdout().get("status").asText()).isEqualTo("REJECTED");
    assertThat(stderr.toString(StandardCharsets.UTF_8)).contains("引用环");
  }

  @Test
  @DisplayName("非法 Schema 文件路径（含 NUL）归类为阶段 A 输入错误而不是未捕获异常")
  void invalidSchemaPathIsConvertedToInvalidSchema() {
    assertThatThrownBy(() -> RunCommand.resolveSchema("bad\u0000.json"))
        .isInstanceOf(InvalidSchemaException.class)
        .hasMessageContaining("非法的 Schema 文件路径");
  }

  @Test
  @DisplayName("--resume 与 --schema 互斥 → 退出码 2，且执行器零调用")
  void schemaWithResumeIsRejectedInStageA() {
    RunCommand command = commandThatMustNotRun();
    command.schema = "qa.quality_gate.v1";
    command.resumeRunId = "run_abc";
    command.message = null;

    assertThat(command.call()).isEqualTo(SingleRunExitCode.INPUT_ERROR.code());
    assertThat(readStdout().get("status").asText()).isEqualTo("REJECTED");
    assertThat(stderr.toString(StandardCharsets.UTF_8)).contains("--schema");
  }

  @Test
  @DisplayName("自定义 Schema 文件：合规输出同样交付 structuredOutput")
  void customSchemaFileProducesStructuredOutput() throws Exception {
    Path schemaFile = workspace.resolve("custom_verdict.schema.json");
    Files.writeString(
        schemaFile,
        "{\"$schema\":\"https://json-schema.org/draft/2020-12/schema\",\"type\":\"object\","
            + "\"required\":[\"verdict\"],\"properties\":{\"verdict\":{\"type\":\"string\"}},"
            + "\"additionalProperties\":false}",
        StandardCharsets.UTF_8);

    RunCommand command = command(new ScriptedProvider("{\"verdict\":\"PASS\"}"));
    command.schema = schemaFile.toString();

    assertThat(command.call()).isZero();
    JsonNode json = readStdout();
    assertThat(json.get("structuredOutput").get("verdict").asText()).isEqualTo("PASS");
  }

  /** 阶段 A 拒绝用例：执行器一旦被调用就立即失败，证明拒绝发生在 Spring 启动 / 受理之前。 */
  private RunCommand commandThatMustNotRun() {
    RunCommand command =
        new RunCommand(
            DEFAULT,
            MAX,
            Duration.ofSeconds(1),
            (request, token, events) -> {
              throw new AssertionError("阶段 A 拒绝后不得进入执行");
            },
            code -> {});
    // 直接实例化时 Picocli 不参与，@Option 的 defaultValue 不会生效，必须显式给出输出模式。
    command.agent = AGENT;
    command.message = "评估发布";
    command.output = "json";
    return command;
  }

  private RunCommand command(ScriptedProvider provider) {
    service = service(provider);
    RunCommand command =
        new RunCommand(
            DEFAULT,
            MAX,
            Duration.ofSeconds(1),
            (request, token, events) -> service.execute(request, token, events),
            code -> {});
    command.agent = AGENT;
    command.message = "评估发布";
    command.output = "json";
    command.schema = "qa.quality_gate.v1";
    return command;
  }

  private DefaultSingleRunService service(ProviderService provider) {
    ProfileRegistry profiles = new ProfileRegistry();
    profiles.register(profile());
    InMemorySessionManager sessions = new InMemorySessionManager();
    RecordingAuditReader audit = new RecordingAuditReader();
    RunEventBus bus = new RunEventBus(64);
    coordinator =
        new RunCoordinator(
            new InMemoryRunStore(),
            bus,
            Clock.systemUTC(),
            Duration.ofSeconds(30),
            new SensitiveDataSanitizer(List.of()),
            false);
    ReActLoop loop =
        new ReActLoop(
            counting(provider, audit),
            promptBuilder(),
            new ToolExecutor(new ToolRegistry(), NO_AUDIT));
    AgentService agentService = new AgentService(profiles, loop, sessions, coordinator);
    return new DefaultSingleRunService(
        profiles,
        sessions,
        agentService,
        coordinator,
        bus,
        audit,
        new SensitiveDataSanitizer(List.of()),
        Clock.systemUTC());
  }

  private PromptBuilder promptBuilder() {
    return new PromptBuilder(
        new ContextLoader(workspace.resolve("agents"), workspace, workspace.resolve("skills")),
        new ToolRegistry(),
        null);
  }

  private static Profile profile() {
    return new Profile(
        AGENT,
        "质量门禁",
        new Profile.Identity(AGENT, "你是质量门禁助手。"),
        new Profile.ProviderRef("stub", "stub-model", null),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(6, 20));
  }

  /** 统计调用次数并把每次调用写进审计快照（让 {@code usage} 与真实链路同形，便于断言 13/14 字段形状）。 */
  private static ProviderService counting(ProviderService provider, RecordingAuditReader audit) {
    return new ProviderService() {
      @Override
      public ProviderResponse chat(String sessionId, Profile profile, ProviderRequest request) {
        return provider.chat(sessionId, profile, request);
      }

      @Override
      public ProviderResponse chatStream(
          String sessionId,
          Profile profile,
          ProviderRequest request,
          com.qualityos.core.provider.StreamDeltaConsumer deltaConsumer,
          CancellationToken cancellationToken) {
        if (deltaConsumer != null
            && request.outputSchema() != null
            && !request.outputSchema().jsonSchema().isEmpty()) {
          // 仅用于确认请求真的带上了 Schema（PromptBuilder/ProviderRequest 接线）。
          audit.requestHadSchema = true;
        }
        ProviderResponse response =
            provider.chatStream(sessionId, profile, request, deltaConsumer, cancellationToken);
        audit.record(sessionId, response);
        return response;
      }
    };
  }

  private JsonNode readStdout() {
    try {
      return MAPPER.readTree(stdout.toString(StandardCharsets.UTF_8));
    } catch (IOException failure) {
      throw new IllegalStateException(
          "stdout 不是合法 JSON：" + stdout.toString(StandardCharsets.UTF_8), failure);
    }
  }

  private static void restoreProperty(String name, String previous) {
    if (previous == null) {
      System.clearProperty(name);
    } else {
      System.setProperty(name, previous);
    }
  }

  /** 只暴露 64 KiB 上限，避免测试里硬编码魔数与实现漂移。 */
  private static final class StructuredOutputValidatorLimit {
    private static final int MAX_SCHEMA_BYTES =
        com.qualityos.core.schema.StructuredOutputValidator.MAX_SCHEMA_BYTES;
  }

  private static final ToolInvocationAuditor NO_AUDIT =
      (sessionId, toolName, inputJson, resultJson, success, errorMessage, durationMs) -> {};

  /** 脚本化 provider：永远是同一段文本（用于「一直非法」的耗尽场景）。 */
  private static final class ScriptedProvider implements ProviderService {

    private final String content;
    private int calls;

    private ScriptedProvider(String content) {
      this.content = content;
    }

    private int calls() {
      return calls;
    }

    @Override
    public ProviderResponse chat(String sessionId, Profile profile, ProviderRequest request) {
      calls++;
      return new ProviderResponse(
          content, List.of(), new Usage(10, 5, 15, 0, null), FinishReason.STOP);
    }
  }

  /** 记录模型调用，供 {@code DefaultSingleRunService} 汇总 usage / 摘要。 */
  private static final class RecordingAuditReader implements RunAuditReader {

    private final List<LlmCallAuditRecord> calls = new ArrayList<>();
    private boolean requestHadSchema;

    private void record(String sessionId, ProviderResponse response) {
      calls.add(
          new LlmCallAuditRecord(
              calls.size() + 1L,
              sessionId,
              null,
              false,
              1,
              "stub",
              "stub-model",
              response.usage(),
              "trace",
              true,
              null,
              1L,
              Instant.now()));
    }

    @Override
    public RunAuditSnapshot readByRunId(String runId) {
      return new RunAuditSnapshot(runId, List.copyOf(calls), List.of());
    }
  }

  private static final class InMemorySessionManager implements SessionManager {

    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicInteger fresh =
        new java.util.concurrent.atomic.AtomicInteger();

    @Override
    public Session getOrCreate(String channel, String userId, String profileName) {
      String id = SessionManager.sessionId(channel, userId, profileName);
      return sessions.computeIfAbsent(id, key -> new Session(key, profileName, channel, userId));
    }

    /** 与持久化实现同义：USAGE/STICKY 复用粘性会话，NEW 另开一条空历史（CLI 每次运行都是 NEW）。 */
    @Override
    public Session open(
        String channel, String userId, String profileName, SessionManager.OpenIntent intent) {
      if (intent != SessionManager.OpenIntent.NEW) {
        return getOrCreate(channel, userId, profileName);
      }
      String id =
          SessionManager.sessionId(channel, userId, profileName, "n" + fresh.incrementAndGet());
      return sessions.computeIfAbsent(id, key -> new Session(key, profileName, channel, userId));
    }

    @Override
    public Optional<Session> get(String sessionId) {
      return Optional.ofNullable(sessions.get(sessionId));
    }

    @Override
    public boolean archive(String sessionId) {
      // 本用例不覆盖归档语义：按「不存在」返回，保持接口完整且不伪造状态迁移。
      return sessions.remove(sessionId) != null;
    }

    @Override
    public List<Session> listRecent(int limit, String status) {
      return sessions.values().stream().limit(limit).toList();
    }

    @Override
    public void save(Session session) {
      sessions.put(session.id(), session);
    }
  }

  private static final class InMemoryRunStore implements RunStore {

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
      RunRecord record = records.get(runId);
      if (record == null || record.status() != RunStatus.ACCEPTED) {
        return false;
      }
      records.put(runId, copy(record, RunStatus.RUNNING, null, null, record.lastSeq(), startedAt));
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
      RunRecord record = records.get(runId);
      if (record == null || record.status().isTerminal()) {
        return false;
      }
      records.put(
          runId,
          copy(
              record,
              terminalStatus,
              terminalReason,
              errorMessage,
              Math.max(lastSeq, record.lastSeq()),
              finishedAt));
      return true;
    }

    @Override
    public void noteProgress(String runId, long lastSeq, boolean partialOutputIncomplete) {
      // 测试不关心进度水位。
    }

    @Override
    public int reconcileOrphanedRuns(Instant now, String terminalReason, String errorMessage) {
      return 0;
    }

    private static RunRecord copy(
        RunRecord source,
        RunStatus status,
        String terminalReason,
        String errorMessage,
        long lastSeq,
        Instant finishedAt) {
      return new RunRecord(
          source.runId(),
          source.sessionId(),
          source.parentRunId(),
          source.profileName(),
          source.entryPoint(),
          source.mode(),
          source.ownerPrincipalId(),
          source.traceId(),
          status,
          terminalReason,
          errorMessage,
          false,
          lastSeq,
          source.acceptedAt(),
          source.startedAt(),
          source.deadlineAt(),
          finishedAt,
          finishedAt);
    }
  }
}
