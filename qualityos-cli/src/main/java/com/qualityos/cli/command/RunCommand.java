package com.qualityos.cli.command;

import com.qualityos.cli.QualityOsRuntime;
import com.qualityos.cli.run.RunCostTextRenderer;
import com.qualityos.cli.run.SingleRunOutputWriter;
import com.qualityos.cli.run.SingleRunShutdownHook;
import com.qualityos.core.interaction.SessionBusyException;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectScopeViolationException;
import com.qualityos.core.run.CancellationToken;
import com.qualityos.core.run.RunEvent;
import com.qualityos.core.run.SingleRunError;
import com.qualityos.core.run.SingleRunExitCode;
import com.qualityos.core.run.SingleRunOutput;
import com.qualityos.core.run.SingleRunOutputFormat;
import com.qualityos.core.run.SingleRunRequest;
import com.qualityos.core.run.SingleRunService;
import com.qualityos.core.schema.InvalidSchemaException;
import com.qualityos.core.schema.OutputSchemaSpec;
import com.qualityos.core.schema.QaSchemaCatalog;
import com.qualityos.core.schema.StructuredOutputValidator;
import com.qualityos.core.security.SensitiveDataSanitizer;
import com.qualityos.core.skill.SkillSelection;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/** {@code qos-agent run}：非交互单次执行入口，stdout 只承载机器可读正文。 */
@Command(name = "run", description = "非交互执行一次 Agent 并返回可解析结果", mixinStandardHelpOptions = true)
public class RunCommand implements Callable<Integer> {

  static final String LOG_TARGET_PROPERTY = "QUALITYOS_LOG_TARGET";
  static final String UNATTENDED_PROPERTY = "qualityos.interaction.unattended";

  /** 035：撞满轮数的终态原因，与 {@code RunStopReason.MAX_ITERATIONS} 同值。 */
  static final String MAX_ITERATIONS_REASON = "MAX_ITERATIONS";

  /** 文件 Schema 派生名长度上限，与 {@code OutputSchemaSpec} 的名字规约一致。 */
  private static final int OUTPUT_SCHEMA_NAME_MAX_LENGTH = 128;

  private static final SensitiveDataSanitizer SANITIZER = new SensitiveDataSanitizer(List.of());

  @Option(
      names = {"-a", "--agent"},
      description = "目标 Agent（Profile 名）")
  String agent;

  @Option(
      names = {"-m", "--message"},
      description = "单次执行输入文本")
  String message;

  @Option(names = "--stdin", description = "从标准输入读取输入（与 --message 互斥）")
  boolean stdin;

  @Option(
      names = "--resume",
      paramLabel = "<runId>",
      description = "恢复被中断的运行（与 --message / --stdin / --session 互斥；Agent 名取自原运行）")
  String resumeRunId;

  @Option(
      names = {"-o", "--output"},
      defaultValue = "text",
      description = "输出模式：text | json | jsonl | json2 | jsonl2")
  String output;

  /**
   * 056：v2 格式下把「部分完成」映射为退出码 3。
   *
   * <p>只与 {@code json2} / {@code jsonl2} 同用；与旧格式同用时阶段 A 拒绝（退出码 2），避免旧退出码契约被隐性改变。
   */
  @Option(names = "--exit-on-partial", description = "json2 / jsonl2 下部分完成（轮数上限、连续失败）返回退出码 3")
  boolean exitOnPartial;

  @Option(
      names = {"-t", "--timeout"},
      description = "总执行预算（秒）；缺省取 qualityos.cli.run.default-timeout")
  Integer timeoutSeconds;

  @Option(
      names = {"-s", "--session"},
      description = "复用既有会话；不存在或 Agent 不匹配则拒绝")
  String sessionId;

  /**
   * 055：估算本次运行费用。
   *
   * <p>用 {@code Boolean} 而不是 {@code boolean}：未指定时跟随部署默认 {@code qualityos.run.cost.enabled}； {@code
   * --cost} / {@code --no-cost} 显式覆盖。费用只写 stderr，stdout 契约不变。
   */
  @Option(
      names = "--cost",
      negatable = true,
      description = "按 llm_calls 用量与配置单价估算本次运行费用（只写 stderr）")
  Boolean cost;

  /** 051：本轮点名的已绑定 Skill（可重复或用逗号分隔）；与 --resume 互斥。 */
  @Option(names = "--skill", split = ",", description = "本轮点名的已绑定 Skill（可重复或用逗号分隔）")
  List<String> skills = List.of();

  /** PRD-Q02：可选项目标识（缺省 default）。 */
  @Option(names = "--project", description = "业务项目标识（仅允许 [a-z0-9][a-z0-9_-]{0,63}）")
  String projectId;

  /** PRD-Q02：可选目标环境标识（缺省 local）。 */
  @Option(names = "--env", description = "目标环境标识（仅允许 [a-z0-9][a-z0-9_-]{0,63}）")
  String env;

  /**
   * 068：要求模型输出符合指定 JSON Schema。
   *
   * <p>取值可以是内置目录名（{@code qa.quality_gate.v1}），也可以是 {@code .json} 自定义 Schema 文件（≤ 64 KiB）。 与 {@code
   * --resume} 互斥：恢复沿用原运行的契约，中途换 Schema 等于换任务。
   */
  @Option(
      names = "--schema",
      paramLabel = "<name|file>",
      description = "结构化输出 Schema：内置名（qa.*.v1）或 .json 文件（≤ 64 KiB），与 --resume 互斥")
  String schema;

  /**
   * PRD-Q04：本轮附图（可重复）。阶段 A 只做路径 / 体积 / Magic Bytes 校验，失败在任何 Spring 启动前以退出码 2 返回。
   *
   * <p>与 {@code --resume} 互斥：恢复沿用原运行的任务，中途换图等于换任务。
   */
  @Option(
      names = "--image",
      paramLabel = "<path>",
      description = "本轮附带的本地图片（可重复；PNG/JPEG/WebP，≤ 5 MiB），与 --resume 互斥")
  List<String> images = List.of();

  private final Duration defaultTimeout;
  private final Duration maxTimeout;
  private final Duration shutdownGrace;
  private final SingleRunExecutor executor;
  private final IntConsumer haltAction;

  public RunCommand() {
    this(
        SingleRunRequest.DEFAULT_TIMEOUT,
        SingleRunRequest.DEFAULT_MAX_TIMEOUT,
        Duration.ofSeconds(3),
        null,
        Runtime.getRuntime()::halt);
  }

  RunCommand(
      Duration defaultTimeout,
      Duration maxTimeout,
      Duration shutdownGrace,
      SingleRunExecutor executor,
      IntConsumer haltAction) {
    this.defaultTimeout = defaultTimeout;
    this.maxTimeout = maxTimeout;
    this.shutdownGrace = shutdownGrace;
    this.executor = executor;
    this.haltAction = haltAction;
  }

  @Override
  public Integer call() {
    StageA stage = stageA();
    PrintStream machineOut = new PrintStream(System.out, true, StandardCharsets.UTF_8);
    if (stage.error() != null) {
      return reject(machineOut, stage, stage.error());
    }
    SingleRunError scopeError = validateProjectScopeStageA(projectId, env);
    if (scopeError != null) {
      return reject(machineOut, stage, scopeError);
    }

    SingleRunRequest request = toRequest(stage);
    SingleRunOutputWriter writer = new SingleRunOutputWriter(machineOut);
    int exitCode = executeAndRender(stage, request, writer);
    machineOut.flush();
    return exitCode;
  }

  /** 阶段 A 的参数快照（把 {@code call()} 压到可读长度）。 */
  private StageA stageA() {
    return validateStageA(
        agent,
        message,
        stdin,
        resumeRunId,
        sessionId,
        exitOnPartial,
        timeoutSeconds,
        output,
        System.in,
        defaultTimeout,
        maxTimeout,
        skills,
        schema,
        images);
  }

  /**
   * 真正跑一次并渲染结果：stdout 只承载机器可读正文，日志被临时改道 stderr，信号钩子负责有界收尾。
   *
   * <p>PRD-Q04：{@code --image} 的本地路径在这里随请求一起进入 Spring，入库为受管附件后再执行。
   */
  private int executeAndRender(
      StageA stage, SingleRunRequest request, SingleRunOutputWriter writer) {
    CancellationToken cancellationToken = new CancellationToken();
    Consumer<RunEvent> events = stage.format().isJsonLines() ? writer::writeEvent : null;

    String previousLogTarget = System.getProperty(LOG_TARGET_PROPERTY);
    String previousUnattended = System.getProperty(UNATTENDED_PROPERTY);
    PrintStream previousOut = System.out;
    SingleRunShutdownHook hook = null;
    int exitCode;
    try {
      System.setProperty(LOG_TARGET_PROPERTY, "System.err");
      System.setProperty(UNATTENDED_PROPERTY, "true");
      System.setOut(System.err);
      hook = SingleRunShutdownHook.install(cancellationToken, shutdownGrace, haltAction);
      SingleRunExecutor runtime =
          executor == null
              ? (req, token, evt) -> runSpring(req, token, evt, stage.images())
              : executor;
      SingleRunOutput result = runtime.execute(request, cancellationToken, events);
      writer.writeFinal(stage.format(), result);
      reportMaxIterationsWarning(result);
      // 055：费用只写 stderr；stdout 仍是 033/035 的固定形状（writer.writeFinal 不读 cost 分量）。
      renderCost(result);
      exitCode = result.exitCode();
    } catch (SessionBusyException busy) {
      SingleRunError error =
          new SingleRunError(
              SingleRunError.SESSION_BUSY,
              safe(busy.getMessage() == null ? "会话正在等待交互响应，暂不可发送新消息" : busy.getMessage()));
      writer.writeFinal(
          stage.format(), SingleRunOutput.rejected(stage.agent(), error, Instant.now()));
      System.err.println(
          "qos-agent run: " + SingleRunError.SESSION_BUSY + " - " + safe(error.message()));
      exitCode = SingleRunExitCode.INPUT_ERROR.code();
    } catch (RuntimeException failure) {
      String detail = safe(failure.getMessage() == null ? "执行失败" : failure.getMessage());
      writer.writeFinal(stage.format(), executionFailure(stage, request));
      System.err.println("qos-agent run: " + SingleRunError.EXECUTION_FAILED + " - " + detail);
      exitCode = SingleRunExitCode.FAILED.code();
    } finally {
      System.setOut(previousOut);
      restoreProperty(LOG_TARGET_PROPERTY, previousLogTarget);
      restoreProperty(UNATTENDED_PROPERTY, previousUnattended);
    }

    if (hook != null) {
      hook.settle();
      if (hook.signalTriggered()) {
        // 信号路径不能返回 QualityOsCli.main 后再次 System.exit，必须由钩子 halt(130)。
        hook.awaitHalted();
      } else {
        hook.uninstall();
      }
    }
    return exitCode;
  }

  /**
   * 把阶段 A 结果翻译成执行请求。
   *
   * <p>恢复请求故意不带 {@code --session}：恢复目标已经蕴含会话，再传一个会让「接着跑」变成「在另一个会话里重新开始」。
   *
   * @param stage 阶段 A 结果
   * @return 单次执行请求
   */
  private SingleRunRequest toRequest(StageA stage) {
    String operatorId = System.getProperty("user.name", "unknown");
    if (stage.resume()) {
      return SingleRunRequest.resumeOf(
          stage.agent(), stage.resumeRunId(), stage.format(), operatorId, projectId, env);
    }
    return new SingleRunRequest(
        stage.agent(),
        stage.message(),
        stage.format(),
        stage.timeout(),
        sessionId,
        operatorId,
        cost,
        stage.skills(),
        false,
        null,
        exitOnPartial ? Boolean.TRUE : null,
        projectId,
        env,
        stage.outputSchema());
  }

  /** PRD-Q02：阶段 A（零 Spring）校验 --project 与 --env 格式及多项目强制模式。 */
  static SingleRunError validateProjectScopeStageA(String rawProject, String rawEnv) {
    boolean noProject = rawProject == null || rawProject.isBlank();
    boolean noEnv = rawEnv == null || rawEnv.isBlank();
    boolean missingAny = noProject || noEnv;
    boolean enforceExplicit = isEnforceExplicitProjectEnabled();
    if (enforceExplicit && missingAny) {
      return new SingleRunError(SingleRunError.INVALID_ARGUMENT, "多项目强制模式下 --project 与 --env 均为必填");
    }
    if (noProject && noEnv) {
      return null;
    }
    try {
      ProjectContext.ofOrDefault(rawProject, rawEnv);
      return null;
    } catch (ProjectScopeViolationException ex) {
      return new SingleRunError(SingleRunError.INVALID_ARGUMENT, ex.getMessage());
    }
  }

  private static boolean isEnforceExplicitProjectEnabled() {
    String prop = System.getProperty("qualityos.project.enforce-explicit");
    if (prop != null && !prop.isBlank()) {
      return Boolean.parseBoolean(prop.trim());
    }
    String envVar = System.getenv("QUALITYOS_PROJECT_ENFORCE_EXPLICIT");
    return envVar != null && Boolean.parseBoolean(envVar.trim());
  }

  /**
   * 035：撞满轮数时在 stderr 补一句人类可读的诊断。
   *
   * <p>只写 stderr：033 的 {@code --output text} 契约要求 stdout 只有答复正文，{@code json} 的 12 个顶层字段也不允许追加，
   * 所以「这次是被轮数上限停下的」只能走诊断流；它不冒充错误，退出码仍是 0。
   */
  private static void renderCost(SingleRunOutput result) {
    if (result == null) {
      return;
    }
    RunCostTextRenderer.render(System.err, result.cost());
  }

  private static void reportMaxIterationsWarning(SingleRunOutput result) {
    if (result == null || !MAX_ITERATIONS_REASON.equals(result.terminalReason())) {
      return;
    }
    System.err.println("qos-agent run: 提示 - " + MAX_ITERATIONS_REASON + "（达到最大轮数，已停止）");
  }

  /**
   * PRD-Q04：启动 Spring、把 {@code --image} 的本地图片入库为受管附件，再执行单次运行。
   *
   * <p>入库发生在受理之前：失败时零运行行、零模型调用。入库后的图片块只携带元数据（{@code mediaId} 等），真正字节在组装上游请求时 由 provider
   * 层按需读取，因此会话与审计里不会出现 Base64。
   *
   * @param imagePaths 阶段 A 已校验过的本地图片路径
   */
  private SingleRunOutput runSpring(
      SingleRunRequest request,
      CancellationToken cancellationToken,
      Consumer<RunEvent> events,
      List<String> imagePaths) {
    try (ConfigurableApplicationContext context =
        new SpringApplicationBuilder(QualityOsRuntime.class)
            .web(WebApplicationType.NONE)
            .bannerMode(Banner.Mode.OFF)
            .logStartupInfo(false)
            .registerShutdownHook(false)
            .properties(UNATTENDED_PROPERTY + "=true")
            .run()) {
      SingleRunService service = context.getBean(SingleRunService.class);
      if (imagePaths != null && !imagePaths.isEmpty()) {
        java.util.List<com.qualityos.core.media.ContentPart> parts =
            ingestImages(
                context,
                imagePaths,
                ProjectContext.ofOrDefault(request.projectId(), request.env()));
        if (service instanceof com.qualityos.core.run.DefaultSingleRunService single) {
          single.requestImages(parts);
        }
      }
      return service.execute(request, cancellationToken, events);
    }
  }

  /**
   * 把本地图片写入受管媒体存储。整个入库在请求作用域内完成（与运行同一个 {@code ProjectContext}）， 因此附件的作用域与运行一致，不会出现"运行在
   * order/fat、图却登记在 default/local"。
   */
  private static java.util.List<com.qualityos.core.media.ContentPart> ingestImages(
      ConfigurableApplicationContext context, List<String> imagePaths, ProjectContext scope) {
    com.qualityos.core.media.MediaStore mediaStore =
        context.getBeanProvider(com.qualityos.core.media.MediaStore.class).getIfAvailable();
    if (mediaStore == null) {
      throw new IllegalStateException("本部署未启用媒体能力，无法处理 --image");
    }
    try (com.qualityos.core.project.ProjectContextHolder.Scope ignored =
        com.qualityos.core.project.ProjectContextHolder.open(scope)) {
      java.util.List<com.qualityos.core.media.ContentPart> parts =
          new java.util.ArrayList<>(imagePaths.size());
      for (String imagePath : imagePaths) {
        byte[] bytes;
        try {
          bytes = Files.readAllBytes(Path.of(imagePath));
        } catch (IOException failure) {
          throw new IllegalStateException("读取 --image 失败: " + clampPath(imagePath));
        }
        String mime = com.qualityos.core.media.MediaSecurityValidator.detectMime(bytes);
        com.qualityos.core.media.MediaAttachment attachment =
            mediaStore.save(
                new com.qualityos.core.media.MediaStore.SaveCommand(
                    bytes,
                    mime,
                    scope.projectId(),
                    scope.env(),
                    null,
                    null,
                    System.getProperty("user.name", "unknown")));
        parts.add(attachment.toImagePart(com.qualityos.core.media.ImagePart.DETAIL_AUTO, ""));
      }
      return List.copyOf(parts);
    }
  }

  private int reject(PrintStream machineOut, StageA stage, SingleRunError error) {
    SingleRunOutput rejected = SingleRunOutput.rejected(stage.agent(), error, Instant.now());
    new SingleRunOutputWriter(machineOut).writeFinal(stage.format(), rejected);
    System.err.println("qos-agent run: " + safe(error.code()) + " - " + safe(error.message()));
    machineOut.flush();
    return SingleRunExitCode.INPUT_ERROR.code();
  }

  private static SingleRunOutput executionFailure(StageA stage, SingleRunRequest request) {
    String sessionId =
        request.sessionId() == null || request.sessionId().isBlank() ? null : request.sessionId();
    return SingleRunOutput.failed(
        stage.agent(),
        null,
        sessionId,
        null,
        new SingleRunError(SingleRunError.EXECUTION_FAILED, safe("执行失败")),
        0L,
        false,
        Instant.now());
  }

  /**
   * 阶段 A（零 Spring）校验：新任务。
   *
   * <p>未指定 {@code --stdin} 时绝不读取输入流；指定时最多读 {@link SingleRunRequest#STDIN_READ_LIMIT} 个字符。
   */
  static StageA validateStageA(
      String agent,
      String message,
      boolean stdin,
      Integer timeoutSeconds,
      String output,
      InputStream input,
      Duration defaultTimeout,
      Duration maxTimeout) {
    return validateStageA(
        agent,
        message,
        stdin,
        null,
        null,
        false,
        timeoutSeconds,
        output,
        input,
        defaultTimeout,
        maxTimeout,
        List.of(),
        null);
  }

  /**
   * 阶段 A（零 Spring）校验：新任务或断点恢复。
   *
   * <p>{@code --resume} 与 {@code --message} / {@code --stdin} / {@code --session}
   * 互斥：恢复接着原会话和原有历史跑，再塞一条新消息会 让「原任务」变成这条新消息，模型看到的任务就错了。指定 {@code --resume} 时 {@code --agent}
   * 可省略——Agent 名只能从原运行记录里取，而阶段 A 没有存储访问，硬猜一个 Agent 会连到错误的 Profile 上。
   *
   * <p>056 的 {@code --exit-on-partial} 只与 v2 格式同用，与旧格式组合在这里拒绝。
   *
   * @param resumeRunId 恢复目标（null 表示普通新任务）
   * @param sessionId 复用会话（与恢复互斥）
   * @param exitOnPartial 056：v2 下部分完成是否返回退出码 3
   * @return 阶段 A 结果
   */
  static StageA validateStageA(
      String agent,
      String message,
      boolean stdin,
      String resumeRunId,
      String sessionId,
      boolean exitOnPartial,
      Integer timeoutSeconds,
      String output,
      InputStream input,
      Duration defaultTimeout,
      Duration maxTimeout,
      List<String> skills) {
    return validateStageA(
        agent,
        message,
        stdin,
        resumeRunId,
        sessionId,
        exitOnPartial,
        timeoutSeconds,
        output,
        input,
        defaultTimeout,
        maxTimeout,
        skills,
        null);
  }

  /**
   * 068 扩展：在上一版基础上解析 {@code --schema}（内置名或 {@code .json} 文件，≤ 64 KiB）。
   *
   * <p>Schema 在这里完成「读文件 + 强校验」，因此非法 Schema 与 {@code --resume} 冲突都在 Spring 启动前以退出码 2 结束
   * （零模型调用、零运行行）。解析失败只回传脱敏后的原因，绝不把 Schema 原文回显到 stderr 或 stdout。
   *
   * @param schema {@code --schema} 取值；null 表示自由文本
   */
  static StageA validateStageA(
      String agent,
      String message,
      boolean stdin,
      String resumeRunId,
      String sessionId,
      boolean exitOnPartial,
      Integer timeoutSeconds,
      String output,
      InputStream input,
      Duration defaultTimeout,
      Duration maxTimeout,
      List<String> skills,
      String schema) {
    return validateStageA(
        agent,
        message,
        stdin,
        resumeRunId,
        sessionId,
        exitOnPartial,
        timeoutSeconds,
        output,
        input,
        defaultTimeout,
        maxTimeout,
        skills,
        schema,
        List.of());
  }

  /**
   * PRD-Q04：在 068 之上解析 {@code --image}（可重复）。
   *
   * <p>这里完成「路径存在且是普通文件 + Magic Bytes + MIME + 体积」的全部校验，因此非法图片在任何 Spring 启动之前以退出码 2 结束
   * （零模型调用、零运行行）。返回的 {@link StageA#images()} 是待入库的本地路径，受理前由 Spring 侧入库为受管附件。
   *
   * @param images {@code --image} 取值（可重复；null / 空表 = 不走图）
   */
  static StageA validateStageA(
      String agent,
      String message,
      boolean stdin,
      String resumeRunId,
      String sessionId,
      boolean exitOnPartial,
      Integer timeoutSeconds,
      String output,
      InputStream input,
      Duration defaultTimeout,
      Duration maxTimeout,
      List<String> skills,
      String schema,
      List<String> images) {
    SingleRunOutputFormat format = SingleRunOutputFormat.fromCli(output);
    if (format == null) {
      return StageA.error(
          SingleRunOutputFormat.TEXT,
          agent,
          new SingleRunError(
              SingleRunError.INVALID_ARGUMENT, "输出模式仅支持 text、json、jsonl、json2、jsonl2"));
    }
    if (exitOnPartial && !format.isVersion2()) {
      return StageA.error(
          format,
          agent,
          new SingleRunError(
              SingleRunError.INVALID_ARGUMENT, "--exit-on-partial 只支持 json2 / jsonl2 输出"));
    }
    Duration defaultBudget =
        defaultTimeout == null ? SingleRunRequest.DEFAULT_TIMEOUT : defaultTimeout;
    Duration maxBudget = maxTimeout == null ? SingleRunRequest.DEFAULT_MAX_TIMEOUT : maxTimeout;
    Duration timeout =
        timeoutSeconds == null ? defaultBudget : Duration.ofSeconds(timeoutSeconds.longValue());
    if (invalidTimeout(timeoutSeconds, timeout, maxBudget)) {
      return StageA.error(
          format,
          agent,
          new SingleRunError(
              SingleRunError.INVALID_ARGUMENT, "timeout 必须在 1.." + maxBudget.toSeconds() + " 秒之间"));
    }
    if (resumeRunId != null) {
      SingleRunError conflict = resumeConflict(skills, schema, images);
      if (conflict != null) {
        return StageA.error(format, agent, conflict);
      }
      return validateResumeStageA(agent, message, stdin, resumeRunId, sessionId, timeout, format);
    }
    List<String> imagePaths;
    try {
      imagePaths = validateImagePaths(images);
    } catch (ImageInputException | com.qualityos.core.media.MediaValidationException invalid) {
      // 路径 / 体积 / Magic Bytes / 张数上限：全部必须在阶段 A 以退出码 2 结束。
      return StageA.error(
          format,
          agent,
          new SingleRunError(SingleRunError.INVALID_ARGUMENT, safe(invalid.getMessage())));
    }
    OutputSchemaSpec outputSchema;
    try {
      outputSchema = resolveSchema(schema);
    } catch (InvalidSchemaException invalid) {
      return StageA.error(
          format,
          agent,
          new SingleRunError(SingleRunError.INVALID_ARGUMENT, safe(invalid.getMessage())));
    }
    return validateNewTaskStageA(
        agent,
        message,
        stdin,
        input,
        format,
        timeout,
        exitOnPartial,
        skills,
        outputSchema,
        imagePaths);
  }

  /** 恢复分支的参数组合冲突（{@code --resume} 与点名 Skill / Schema / 图片互斥）。 */
  private static SingleRunError resumeConflict(
      List<String> skills, String schema, List<String> images) {
    if (skills != null && !skills.isEmpty()) {
      return new SingleRunError(
          SingleRunError.INVALID_ARGUMENT, "--resume 与 --skill 互斥：恢复沿用原运行的提示");
    }
    if (schema != null && !schema.isBlank()) {
      return new SingleRunError(
          SingleRunError.INVALID_ARGUMENT, "--resume 与 --schema 互斥：恢复沿用原运行的结构化输出契约");
    }
    if (images != null && !images.isEmpty()) {
      return new SingleRunError(
          SingleRunError.INVALID_ARGUMENT, "--resume 与 --image 互斥：恢复沿用原运行的任务");
    }
    return null;
  }

  /**
   * PRD-Q04：校验 {@code --image} 路径（存在 / 普通文件 / 体积 / Magic Bytes / 张数），返回绝对路径清单。
   *
   * <p>零 Spring、零模型调用；只读文件首 12 字节判 Magic Bytes，不整读大文件（先 {@code Files.size()} 再读头）。
   */
  static List<String> validateImagePaths(List<String> raw) {
    if (raw == null || raw.isEmpty()) {
      return List.of();
    }
    com.qualityos.core.media.MediaSecurityValidator validator =
        new com.qualityos.core.media.MediaSecurityValidator();
    validator.validateCount(raw.size());
    List<String> resolved = new java.util.ArrayList<>(raw.size());
    for (String entry : raw) {
      if (entry == null || entry.isBlank()) {
        throw new ImageInputException("--image 路径不能为空");
      }
      Path path;
      try {
        path = Path.of(entry.trim());
      } catch (java.nio.file.InvalidPathException invalidPath) {
        throw new ImageInputException("--image 路径非法: " + clampPath(entry));
      }
      if (!Files.isRegularFile(path)) {
        throw new ImageInputException("--image 不是普通文件: " + clampPath(entry));
      }
      try {
        long size = Files.size(path);
        if (size <= 0) {
          throw new ImageInputException("--image 文件为空: " + clampPath(entry));
        }
        if (size > validator.maxBytes()) {
          throw new ImageInputException(
              "--image 超过体积上限（"
                  + size
                  + " > "
                  + validator.maxBytes()
                  + " 字节）: "
                  + clampPath(entry));
        }
        byte[] header;
        try (InputStream input = Files.newInputStream(path)) {
          header =
              input.readNBytes(com.qualityos.core.media.MediaSecurityValidator.MAGIC_PROBE_BYTES);
        }
        if (com.qualityos.core.media.MediaSecurityValidator.detectMime(header) == null) {
          throw new ImageInputException("--image 内容不是受支持的图片（PNG/JPEG/WebP）: " + clampPath(entry));
        }
      } catch (IOException failure) {
        throw new ImageInputException("--image 读取失败: " + clampPath(entry));
      }
      resolved.add(path.toAbsolutePath().toString());
    }
    return List.copyOf(resolved);
  }

  /** 阶段 A 图片输入错误：只用于把 {@link SingleRunError} 带出，不跨阶段传播。 */
  static final class ImageInputException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    ImageInputException(String message) {
      super(message);
    }
  }

  /**
   * 068：把 {@code --schema} 解析为可执行规格（零 Spring，只在阶段 A 调用）。
   *
   * <p>三种取值：空 → null（自由文本）；以 {@code .json} 结尾或指向已存在的普通文件 → 读取该文件（≤ 64 KiB）作为自定义 Schema；
   * 其余一律当内置目录名。文件不存在时明确报「找不到 Schema 文件」，而不是把它当成未知内置名——两种错的修复动作完全不同。
   *
   * @param raw {@code --schema} 原始取值
   * @return 规格或 null
   * @throws InvalidSchemaException 文件不可读、超限或 Schema 本身非法
   */
  static OutputSchemaSpec resolveSchema(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    String value = raw.strip();
    // 契约顺序：先查内置目录，再判定为 .json/已存在文件（避免同名本地文件遮蔽内置 Schema）。
    if (QaSchemaCatalog.shared().isBuiltIn(value)) {
      return QaSchemaCatalog.shared().resolve(value);
    }
    Path path;
    try {
      path = looksLikeFile(value) ? Path.of(value) : null;
    } catch (java.nio.file.InvalidPathException invalidPath) {
      throw new InvalidSchemaException("非法的 Schema 文件路径: " + clampPath(value));
    }
    if (path == null) {
      return QaSchemaCatalog.shared().resolve(value);
    }
    if (!Files.isRegularFile(path)) {
      throw new InvalidSchemaException("找不到 Schema 文件: " + clampPath(value));
    }
    byte[] bytes;
    try {
      // 先看大小再读：直接 readAllBytes 一个超大文件会先把内存撑爆，再谈「超限」就晚了。
      if (Files.size(path) > StructuredOutputValidator.MAX_SCHEMA_BYTES) {
        throw new InvalidSchemaException(
            "Schema 文件超过 "
                + StructuredOutputValidator.MAX_SCHEMA_BYTES
                + " 字节上限: "
                + clampPath(value));
      }
      bytes = Files.readAllBytes(path);
    } catch (IOException failure) {
      throw new InvalidSchemaException("读取 Schema 文件失败: " + clampPath(value));
    }
    if (bytes.length > StructuredOutputValidator.MAX_SCHEMA_BYTES) {
      throw new InvalidSchemaException(
          "Schema 文件超过 "
              + StructuredOutputValidator.MAX_SCHEMA_BYTES
              + " 字节上限: "
              + clampPath(value));
    }
    String json = new String(bytes, StandardCharsets.UTF_8);
    String name = schemaNameOf(path);
    return new OutputSchemaSpec(
        name,
        OutputSchemaSpec.DEFAULT_VERSION,
        json,
        false,
        OutputSchemaSpec.DEFAULT_MAX_REPAIR_ATTEMPTS);
  }

  /** 判定 {@code --schema} 是否按文件处理：{@code .json} 后缀或已存在的普通文件。 */
  private static boolean looksLikeFile(String value) {
    if (endsWithJson(value)) {
      return true;
    }
    try {
      return Files.isRegularFile(Path.of(value));
    } catch (java.nio.file.InvalidPathException invalidPath) {
      return false;
    }
  }

  /** ASCII 大小写无关的 {@code .json} 后缀判定（不用 {@code toLowerCase()}，避免 Locale 依赖）。 */
  private static boolean endsWithJson(String value) {
    String suffix = ".json";
    if (value.length() < suffix.length()) {
      return false;
    }
    int offset = value.length() - suffix.length();
    for (int index = 0; index < suffix.length(); index++) {
      char actual = value.charAt(offset + index);
      char expected = suffix.charAt(index);
      if (actual >= 'A' && actual <= 'Z') {
        actual = (char) (actual + ('a' - 'A'));
      }
      if (actual != expected) {
        return false;
      }
    }
    return true;
  }

  /** 文件 Schema 的名字取文件名主干，去掉非 {@code [a-zA-Z0-9._-]} 字符后仍为空则用 {@code custom}。 */
  private static String schemaNameOf(Path path) {
    Path fileName = path.getFileName();
    String base = fileName == null ? "" : fileName.toString();
    int dot = base.lastIndexOf('.');
    if (dot > 0) {
      base = base.substring(0, dot);
    }
    StringBuilder safeName = new StringBuilder();
    for (int index = 0;
        index < base.length() && safeName.length() < OUTPUT_SCHEMA_NAME_MAX_LENGTH;
        index++) {
      char ch = base.charAt(index);
      boolean allowed =
          (ch >= 'a' && ch <= 'z')
              || (ch >= 'A' && ch <= 'Z')
              || (ch >= '0' && ch <= '9')
              || ch == '.'
              || ch == '_'
              || ch == '-';
      if (allowed) {
        safeName.append(ch);
      }
    }
    return safeName.length() == 0 ? "custom" : safeName.toString();
  }

  /** 错误消息里的路径回显上限：避免超长路径撑爆 stderr。 */
  private static String clampPath(String value) {
    String text = value.replaceAll("[\r\n]", "_");
    return text.length() > 160 ? text.substring(0, 160) + "…" : text;
  }

  /**
   * 新任务分支的阶段 A 校验（从 {@link #validateStageA} 拆出，避免 P3C 的 80 行上限）。
   *
   * <p>051 的点名 Skill 只做语法校验（安全名 / 空白 / 上限 / 去重），不读盘——阶段 A 是零 Spring 入口。
   */
  /** PRD-Q04：带图片路径的新任务校验（{@code imagePaths} 已由 {@link #validateImagePaths} 校验）。 */
  private static StageA validateNewTaskStageA(
      String agent,
      String message,
      boolean stdin,
      InputStream input,
      SingleRunOutputFormat format,
      Duration timeout,
      boolean exitOnPartial,
      List<String> skills,
      OutputSchemaSpec outputSchema,
      List<String> imagePaths) {
    if (agent == null || agent.isBlank()) {
      return StageA.error(
          format, agent, new SingleRunError(SingleRunError.INVALID_ARGUMENT, "必须指定 --agent"));
    }
    // 纯图消息（--image 且无文字）允许既不给 --message 也不给 --stdin。
    boolean hasImages = imagePaths != null && !imagePaths.isEmpty();
    if (!hasImages && stdin == (message != null)) {
      return StageA.error(
          format,
          agent,
          new SingleRunError(SingleRunError.INVALID_ARGUMENT, "必须且只能指定 --message 或 --stdin 之一"));
    }
    if (hasImages && stdin && message != null) {
      return StageA.error(
          format,
          agent,
          new SingleRunError(SingleRunError.INVALID_ARGUMENT, "必须且只能指定 --message 或 --stdin 之一"));
    }
    String text = message;
    if (stdin) {
      try {
        text = readBounded(input);
      } catch (IOException failure) {
        return StageA.error(
            format, agent, new SingleRunError(SingleRunError.INVALID_ARGUMENT, "读取标准输入失败"));
      }
    }
    if (text == null) {
      // 纯图消息：正文按空串处理（与 Web 侧 requireMessageOrMedia 同口径）。
      text = "";
    }
    SingleRunRequest request =
        new SingleRunRequest(
            agent,
            text,
            format,
            timeout,
            null,
            null,
            null,
            skills,
            false,
            null,
            exitOnPartial ? Boolean.TRUE : null);
    SingleRunError inputError = request.stageOneInputError();
    if (inputError != null) {
      // 纯图消息的空正文是合法的：只有"无图且正文为空"才按 EMPTY_INPUT 拒绝（stageOneInputError 已覆盖无图场景）。
      if (!(hasImages && inputError.code().equals(SingleRunError.EMPTY_INPUT))) {
        return StageA.error(format, agent, inputError);
      }
    }
    return new StageA(
        format,
        agent,
        text,
        timeout,
        null,
        false,
        null,
        SkillSelection.normalize(skills).skills(),
        outputSchema,
        imagePaths);
  }

  /** 恢复分支的阶段 A 校验：只拦参数组合错误，不去碰存储（拒绝留给阶段 B）。 */
  private static StageA validateResumeStageA(
      String agent,
      String message,
      boolean stdin,
      String resumeRunId,
      String sessionId,
      Duration timeout,
      SingleRunOutputFormat format) {
    if (resumeRunId.isBlank()) {
      return StageA.error(
          format,
          agent,
          new SingleRunError(SingleRunError.INVALID_ARGUMENT, "恢复必须指定 --resume <runId>，不能为空"));
    }
    if (message != null || stdin) {
      return StageA.error(
          format,
          agent,
          new SingleRunError(
              SingleRunError.INVALID_ARGUMENT,
              "--resume 与 --message / --stdin 互斥：恢复接着原会话运行，不接受新输入"));
    }
    if (sessionId != null && !sessionId.isBlank()) {
      return StageA.error(
          format,
          agent,
          new SingleRunError(SingleRunError.INVALID_ARGUMENT, "--resume 与 --session 互斥：恢复目标已包含会话"));
    }
    SingleRunError inputError =
        SingleRunRequest.resumeOf(agent, resumeRunId, format, null).stageOneInputError();
    if (inputError != null) {
      return StageA.error(format, agent, inputError);
    }
    return new StageA(format, agent, null, timeout, null, true, resumeRunId, List.of(), null);
  }

  private static boolean invalidTimeout(
      Integer timeoutSeconds, Duration timeout, Duration maxBudget) {
    if (timeoutSeconds == null) {
      return false;
    }
    if (timeoutSeconds.intValue() < 1) {
      return true;
    }
    return timeout.compareTo(maxBudget) > 0;
  }

  private static String readBounded(InputStream input) throws IOException {
    if (input == null) {
      return "";
    }
    StringBuilder builder = new StringBuilder();
    Reader reader = new InputStreamReader(input, StandardCharsets.UTF_8);
    char[] buffer = new char[4096];
    while (builder.length() < SingleRunRequest.STDIN_READ_LIMIT) {
      int remaining = SingleRunRequest.STDIN_READ_LIMIT - builder.length();
      int read = reader.read(buffer, 0, Math.min(buffer.length, remaining));
      if (read < 0) {
        break;
      }
      builder.append(buffer, 0, read);
    }
    return builder.toString();
  }

  private static void restoreProperty(String name, String previous) {
    if (previous == null) {
      System.clearProperty(name);
    } else {
      System.setProperty(name, previous);
    }
  }

  private static String safe(String value) {
    return value == null ? null : SANITIZER.sanitizeForLog(value);
  }

  /**
   * 阶段 A 结果。
   *
   * @param resume 057：是否为断点恢复（恢复时 {@code message} 恒为 null）
   * @param resumeRunId 057：恢复目标
   * @param outputSchema 068：已通过阶段 A 强校验的结构化输出规格；null = 自由文本
   */
  record StageA(
      SingleRunOutputFormat format,
      String agent,
      String message,
      Duration timeout,
      SingleRunError error,
      boolean resume,
      String resumeRunId,
      List<String> skills,
      OutputSchemaSpec outputSchema,
      List<String> images) {

    StageA {
      images = images == null ? List.of() : List.copyOf(images);
    }

    /** 既有 9 参兼容构造：不带图片。 */
    StageA(
        SingleRunOutputFormat format,
        String agent,
        String message,
        Duration timeout,
        SingleRunError error,
        boolean resume,
        String resumeRunId,
        List<String> skills,
        OutputSchemaSpec outputSchema) {
      this(
          format,
          agent,
          message,
          timeout,
          error,
          resume,
          resumeRunId,
          skills,
          outputSchema,
          List.of());
    }

    private static StageA error(SingleRunOutputFormat format, String agent, SingleRunError error) {
      return new StageA(format, agent, null, null, error, false, null, List.of(), null, List.of());
    }
  }

  /** 可注入的执行器：生产启动 Spring，单测直接返回终态。 */
  @FunctionalInterface
  interface SingleRunExecutor {
    SingleRunOutput execute(
        SingleRunRequest request, CancellationToken cancellationToken, Consumer<RunEvent> events);
  }
}
