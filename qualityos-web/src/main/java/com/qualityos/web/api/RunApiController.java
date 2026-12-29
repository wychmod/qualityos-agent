package com.qualityos.web.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.agent.AgentService;
import com.qualityos.core.interaction.InteractionPolicy;
import com.qualityos.core.interaction.InteractionService;
import com.qualityos.core.interaction.SessionBusyException;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.project.ProjectScopeViolationException;
import com.qualityos.core.run.RunAuditReader;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.run.RunEvent;
import com.qualityos.core.run.RunEventBus;
import com.qualityos.core.run.RunEventSubscriber;
import com.qualityos.core.run.RunEventType;
import com.qualityos.core.run.RunMode;
import com.qualityos.core.run.RunRecord;
import com.qualityos.core.schema.OutputSchemaSpec;
import com.qualityos.core.security.AccessAuthorizer;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.security.RunAction;
import com.qualityos.core.security.SessionAction;
import com.qualityos.core.session.Session;
import com.qualityos.core.session.SessionManager;
import com.qualityos.core.trace.TraceContext;
import com.qualityos.web.api.dto.LlmCallAuditView;
import com.qualityos.web.api.dto.OutputSchemaRequest;
import com.qualityos.web.api.dto.RunAuditView;
import com.qualityos.web.api.dto.RunCancelView;
import com.qualityos.web.api.dto.RunStatusView;
import com.qualityos.web.api.dto.RunSummaryView;
import com.qualityos.web.api.dto.StartRunRequest;
import com.qualityos.web.api.dto.SyncRunRequest;
import com.qualityos.web.api.dto.SyncRunView;
import com.qualityos.web.api.dto.ToolInvocationAuditView;
import com.qualityos.web.common.ApiResponse;
import com.qualityos.web.error.ResourceNotFoundException;
import com.qualityos.web.project.ProjectScopeRequestSupport;
import com.qualityos.web.security.SecurityProperties;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** 流式运行、状态、取消和审计。握手前的错误仍走五字段信封。 */
@RestController
@SuppressFBWarnings(
    value = {"SPRING_ENDPOINT", "EI_EXPOSE_REP2"},
    justification =
        "这些端点在方法内调用 AccessAuthorizer，未认证 401、越权 403。"
            + "注入的 ProfileRegistry 与 ObjectMapper 是协作者，本类不把它们返回给调用方。")
public class RunApiController {

  /** PRD-Q05：回调头白名单（契约 §1）。 */
  private static final java.util.regex.Pattern CALLBACK_HEADER_PATTERN =
      java.util.regex.Pattern.compile("^X-Callback-[A-Za-z0-9-]+$");

  private final SessionManager sessionManager;
  private final ProfileRegistry profileRegistry;
  private final AgentService agentService;
  private final RunCoordinator coordinator;
  private final RunEventBus bus;
  private final RunAuditReader auditReader;
  private final com.qualityos.core.run.RunSummaryReader summaryReader;
  private final AccessAuthorizer authorizer;
  private final InteractionService interactionService;
  private final AsyncTaskExecutor executor;
  private final ObjectMapper objectMapper;
  private final boolean enforced;
  private final InteractionPolicy interactionPolicy;

  /** 047：上下文取舍诊断的暂存（可空：轻量装配没有它时端点恒 404）。 */
  private final com.qualityos.core.prompt.ContextDiagnosticsStore contextDiagnosticsStore;

  /** 057：快照读取口（可空：轻量装配没有它时两个只读端点恒 404）。 */
  private final com.qualityos.core.checkpoint.RunCheckpointService checkpointService;

  /**
   * 058：恢复前校验端口（可空：轻量装配没有它时核对端点如实报告「未启用核对」）。
   *
   * <p>注入的是 057 的 {@link com.qualityos.core.checkpoint.ResumePreflight} 而不是核对器本体：只读端点必须与恢复入口
   * **看同一份结论**，否则界面说「能恢复」、CLI 却拒绝，用户无从判断谁对。
   */
  private final com.qualityos.core.checkpoint.ResumePreflight resumePreflight;

  /** 068：同步入口复用的 60 秒调用出口（可空：轻量装配下同步端点返回 404，而不是装配失败）。 */
  private final AgentCallExecutor agentCallExecutor;

  /** PRD-Q04：请求附图解析器（未启用媒体时带图请求明确 400）。 */
  private final MediaReferenceResolver mediaReferenceResolver;

  /** PRD-Q05：异步受理与投递前校验（可空：轻量装配下 {@code /runs/async} 返回 404）。 */
  private final com.qualityos.core.run.AsyncRunService asyncRunService;

  private final com.qualityos.core.webhook.WebhookUrlValidator webhookUrlValidator;

  public RunApiController(
      SessionManager sessionManager,
      ProfileRegistry profileRegistry,
      AgentService agentService,
      RunCoordinator coordinator,
      RunEventBus bus,
      RunAuditReader auditReader,
      com.qualityos.core.run.RunSummaryReader summaryReader,
      AccessAuthorizer authorizer,
      InteractionService interactionService,
      @Qualifier("agentCallTaskExecutor") AsyncTaskExecutor executor,
      ObjectMapper objectMapper,
      SecurityProperties securityProperties,
      InteractionPolicy interactionPolicy) {
    this(
        sessionManager,
        profileRegistry,
        agentService,
        coordinator,
        bus,
        auditReader,
        summaryReader,
        authorizer,
        interactionService,
        executor,
        objectMapper,
        securityProperties,
        interactionPolicy,
        null,
        null,
        null,
        null);
  }

  /**
   * 047 / 057 完整装配：额外注入上下文诊断暂存与快照读取口（均可空）。
   *
   * <p>两者都可空是刻意的：轻量装配（单测 standalone、未开快照部署）不需要它们，端点据 null 返回 404，而不是让整个控制器装配失败。
   *
   * @param contextDiagnosticsStore 上下文诊断暂存（可空）
   * @param checkpointService 运行快照读取口（可空）
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：两个参数都是注入的只读服务（内部集合由锁或不可变快照保护），"
              + "本类不返回它们，只在端点里读。撤销条件：新增暴露相应字段的 getter 或 public 字段。")
  public RunApiController(
      SessionManager sessionManager,
      ProfileRegistry profileRegistry,
      AgentService agentService,
      RunCoordinator coordinator,
      RunEventBus bus,
      RunAuditReader auditReader,
      com.qualityos.core.run.RunSummaryReader summaryReader,
      AccessAuthorizer authorizer,
      InteractionService interactionService,
      @Qualifier("agentCallTaskExecutor") AsyncTaskExecutor executor,
      ObjectMapper objectMapper,
      SecurityProperties securityProperties,
      InteractionPolicy interactionPolicy,
      com.qualityos.core.prompt.ContextDiagnosticsStore contextDiagnosticsStore,
      com.qualityos.core.checkpoint.RunCheckpointService checkpointService) {
    this(
        sessionManager,
        profileRegistry,
        agentService,
        coordinator,
        bus,
        auditReader,
        summaryReader,
        authorizer,
        interactionService,
        executor,
        objectMapper,
        securityProperties,
        interactionPolicy,
        contextDiagnosticsStore,
        checkpointService,
        null,
        null);
  }

  /**
   * 058 装配（不含 068 同步入口）：保留旧签名，避免既有调用方与单测被迫改写。
   *
   * @param resumePreflight 恢复前校验端口（可空）
   */
  public RunApiController(
      SessionManager sessionManager,
      ProfileRegistry profileRegistry,
      AgentService agentService,
      RunCoordinator coordinator,
      RunEventBus bus,
      RunAuditReader auditReader,
      com.qualityos.core.run.RunSummaryReader summaryReader,
      AccessAuthorizer authorizer,
      InteractionService interactionService,
      @Qualifier("agentCallTaskExecutor") AsyncTaskExecutor executor,
      ObjectMapper objectMapper,
      SecurityProperties securityProperties,
      InteractionPolicy interactionPolicy,
      com.qualityos.core.prompt.ContextDiagnosticsStore contextDiagnosticsStore,
      com.qualityos.core.checkpoint.RunCheckpointService checkpointService,
      com.qualityos.core.checkpoint.ResumePreflight resumePreflight) {
    this(
        sessionManager,
        profileRegistry,
        agentService,
        coordinator,
        bus,
        auditReader,
        summaryReader,
        authorizer,
        interactionService,
        executor,
        objectMapper,
        securityProperties,
        interactionPolicy,
        contextDiagnosticsStore,
        checkpointService,
        resumePreflight,
        null);
  }

  /**
   * 058 / 068 完整装配：额外注入恢复前校验端口与同步调用出口（均可空）。
   *
   * @param resumePreflight 恢复前校验端口；null 表示本部署未装配恢复能力（核对端点如实回报 {@code RESUME_UNAVAILABLE}）
   * @param agentCallExecutor 同步调用出口；null 表示本部署未启用同步端点（404）
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：resumePreflight 是装配根注入的只读协作者（内部只持有只读端口），"
              + "本类不返回它，只在端点里调用校验。撤销条件：新增暴露该字段的 getter。")
  public RunApiController(
      SessionManager sessionManager,
      ProfileRegistry profileRegistry,
      AgentService agentService,
      RunCoordinator coordinator,
      RunEventBus bus,
      RunAuditReader auditReader,
      com.qualityos.core.run.RunSummaryReader summaryReader,
      AccessAuthorizer authorizer,
      InteractionService interactionService,
      @Qualifier("agentCallTaskExecutor") AsyncTaskExecutor executor,
      ObjectMapper objectMapper,
      SecurityProperties securityProperties,
      InteractionPolicy interactionPolicy,
      com.qualityos.core.prompt.ContextDiagnosticsStore contextDiagnosticsStore,
      com.qualityos.core.checkpoint.RunCheckpointService checkpointService,
      com.qualityos.core.checkpoint.ResumePreflight resumePreflight,
      AgentCallExecutor agentCallExecutor) {
    this(
        sessionManager,
        profileRegistry,
        agentService,
        coordinator,
        bus,
        auditReader,
        summaryReader,
        authorizer,
        interactionService,
        executor,
        objectMapper,
        securityProperties,
        interactionPolicy,
        contextDiagnosticsStore,
        checkpointService,
        resumePreflight,
        agentCallExecutor,
        (MediaReferenceResolver) null);
  }

  /**
   * PRD-Q04 完整装配：额外注入受管媒体读取口与安全校验器，用于把请求里的 {@code mediaIds} 解析为图片块。
   *
   * <p>两者用 {@code ObjectProvider} 可选注入：只跑运行端点的轻量切片没有媒体装配，此时带图请求明确 400（而不是静默丢图）。
   */
  @org.springframework.beans.factory.annotation.Autowired
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "CT_CONSTRUCTOR_THROW",
      justification =
          "确认误报：本构造器只做字段赋值与一次纯函数式映射（依赖缺席 → 「未启用」解析器），自身不抛异常；"
              + "被委派的内部主构造同样只赋值。类无 finalize，也不暴露 this 给外部。"
              + "撤销条件：构造器开始执行可失败的副作用或把 this 传出。")
  public RunApiController(
      SessionManager sessionManager,
      ProfileRegistry profileRegistry,
      AgentService agentService,
      RunCoordinator coordinator,
      RunEventBus bus,
      RunAuditReader auditReader,
      com.qualityos.core.run.RunSummaryReader summaryReader,
      AccessAuthorizer authorizer,
      InteractionService interactionService,
      @Qualifier("agentCallTaskExecutor") AsyncTaskExecutor executor,
      ObjectMapper objectMapper,
      SecurityProperties securityProperties,
      InteractionPolicy interactionPolicy,
      com.qualityos.core.prompt.ContextDiagnosticsStore contextDiagnosticsStore,
      com.qualityos.core.checkpoint.RunCheckpointService checkpointService,
      com.qualityos.core.checkpoint.ResumePreflight resumePreflight,
      AgentCallExecutor agentCallExecutor,
      org.springframework.beans.factory.ObjectProvider<com.qualityos.core.media.MediaStore>
          mediaStore,
      org.springframework.beans.factory.ObjectProvider<
              com.qualityos.core.media.MediaSecurityValidator>
          mediaSecurityValidator,
      org.springframework.beans.factory.ObjectProvider<com.qualityos.core.run.AsyncRunService>
          asyncRunService,
      org.springframework.beans.factory.ObjectProvider<
              com.qualityos.core.webhook.WebhookUrlValidator>
          webhookUrlValidator) {
    this(
        sessionManager,
        profileRegistry,
        agentService,
        coordinator,
        bus,
        auditReader,
        summaryReader,
        authorizer,
        interactionService,
        executor,
        objectMapper,
        securityProperties,
        interactionPolicy,
        contextDiagnosticsStore,
        checkpointService,
        resumePreflight,
        agentCallExecutor,
        resolveMediaReferenceResolver(
            mediaStore.getIfAvailable(), mediaSecurityValidator.getIfAvailable()),
        asyncRunService.getIfAvailable(),
        webhookUrlValidator.getIfAvailable());
  }

  /**
   * 装配期解析媒体引用器：任一依赖缺席即「未启用」（带图请求随后明确 400，而不是静默丢图）。
   *
   * <p>刻意写成静态方法而不是在构造器里 new：构造器里抛出异常会被判为「半初始化对象可被终结器攻击」 （{@code
   * CT_CONSTRUCTOR_THROW}），而这里只需一个纯函数式的映射。
   */
  private static MediaReferenceResolver resolveMediaReferenceResolver(
      com.qualityos.core.media.MediaStore store,
      com.qualityos.core.media.MediaSecurityValidator validator) {
    return store == null || validator == null
        ? MediaReferenceResolver.disabled()
        : new MediaReferenceResolver(store, validator);
  }

  /** 内部主构造：显式解析器（可空 = 本部署未启用媒体能力）。 */
  public RunApiController(
      SessionManager sessionManager,
      ProfileRegistry profileRegistry,
      AgentService agentService,
      RunCoordinator coordinator,
      RunEventBus bus,
      RunAuditReader auditReader,
      com.qualityos.core.run.RunSummaryReader summaryReader,
      AccessAuthorizer authorizer,
      InteractionService interactionService,
      @Qualifier("agentCallTaskExecutor") AsyncTaskExecutor executor,
      ObjectMapper objectMapper,
      SecurityProperties securityProperties,
      InteractionPolicy interactionPolicy,
      com.qualityos.core.prompt.ContextDiagnosticsStore contextDiagnosticsStore,
      com.qualityos.core.checkpoint.RunCheckpointService checkpointService,
      com.qualityos.core.checkpoint.ResumePreflight resumePreflight,
      AgentCallExecutor agentCallExecutor,
      MediaReferenceResolver mediaReferenceResolver) {
    this(
        sessionManager,
        profileRegistry,
        agentService,
        coordinator,
        bus,
        auditReader,
        summaryReader,
        authorizer,
        interactionService,
        executor,
        objectMapper,
        securityProperties,
        interactionPolicy,
        contextDiagnosticsStore,
        checkpointService,
        resumePreflight,
        agentCallExecutor,
        mediaReferenceResolver,
        null,
        null);
  }

  /**
   * PRD-Q05 完整装配：额外注入异步受理服务与回调地址校验器（均可空）。
   *
   * <p>两者可空是刻意的：轻量装配（standalone 单测、无回调部署）不需要它们，端点据 null 返回 404， 而不是让整个控制器装配失败。
   *
   * @param asyncRunService 异步受理服务；缺席表示本部署未启用异步入口
   * @param webhookUrlValidator 回调地址校验器；缺席表示任何回调地址都会被拒（fail-closed）
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "CT_CONSTRUCTOR_THROW",
      justification =
          "确认误报：本构造器只做字段赋值与三次纯函数式归一（依赖缺席 → 「未启用」实现），自身不抛异常；"
              + "被委派的内部主构造同样只赋值。类无 finalize，也不暴露 this 给外部。"
              + "撤销条件：构造器开始执行可失败的副作用或把 this 传出。")
  public RunApiController(
      SessionManager sessionManager,
      ProfileRegistry profileRegistry,
      AgentService agentService,
      RunCoordinator coordinator,
      RunEventBus bus,
      RunAuditReader auditReader,
      com.qualityos.core.run.RunSummaryReader summaryReader,
      AccessAuthorizer authorizer,
      InteractionService interactionService,
      @Qualifier("agentCallTaskExecutor") AsyncTaskExecutor executor,
      ObjectMapper objectMapper,
      SecurityProperties securityProperties,
      InteractionPolicy interactionPolicy,
      com.qualityos.core.prompt.ContextDiagnosticsStore contextDiagnosticsStore,
      com.qualityos.core.checkpoint.RunCheckpointService checkpointService,
      com.qualityos.core.checkpoint.ResumePreflight resumePreflight,
      AgentCallExecutor agentCallExecutor,
      MediaReferenceResolver mediaReferenceResolver,
      com.qualityos.core.run.AsyncRunService asyncRunService,
      com.qualityos.core.webhook.WebhookUrlValidator webhookUrlValidator) {
    this.sessionManager = sessionManager;
    this.profileRegistry = profileRegistry;
    this.agentService = agentService;
    this.coordinator = coordinator;
    this.bus = bus;
    this.auditReader = auditReader;
    this.summaryReader =
        summaryReader == null
            ? new com.qualityos.core.run.AuditRunSummaryReader(auditReader)
            : summaryReader;
    this.authorizer = authorizer;
    this.interactionService = interactionService;
    this.executor = executor;
    this.objectMapper = objectMapper;
    this.enforced = securityProperties.enforced();
    this.interactionPolicy =
        interactionPolicy == null ? InteractionPolicy.defaults() : interactionPolicy;
    this.contextDiagnosticsStore = contextDiagnosticsStore;
    this.checkpointService = checkpointService;
    this.resumePreflight = resumePreflight;
    this.agentCallExecutor = agentCallExecutor;
    this.mediaReferenceResolver =
        mediaReferenceResolver == null ? MediaReferenceResolver.disabled() : mediaReferenceResolver;
    this.asyncRunService = asyncRunService;
    this.webhookUrlValidator = webhookUrlValidator;
  }

  /**
   * 057：读取某次运行的最新快照（只读）。
   *
   * <p>鉴权与 {@code /api/v1/runs/{runId}} 完全同口径：未认证 401、无对象访问权 403、运行不存在 404。运行存在但从未写过快照同样是 404——
   * 「没有快照」就是没有可恢复现场，不编造一条空记录。
   *
   * <p>返回的是脱敏后的投影，不是 {@code payload_json} 原文：待核对项、进度、剩余预算都以只读视图暴露。
   */
  @GetMapping("/api/v1/runs/{runId}/checkpoints/latest")
  public ApiResponse<com.qualityos.web.api.dto.RunCheckpointView> latestCheckpoint(
      @PathVariable String runId) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    RunRecord record = requireRun(runId);
    authorizer.requireRunAccess(principal, record, RunAction.READ);
    if (checkpointService == null) {
      throw new ResourceNotFoundException("本次部署未启用运行快照");
    }
    com.qualityos.core.checkpoint.RunCheckpoint checkpoint =
        checkpointService
            .latest(record.runId())
            .orElseThrow(() -> new ResourceNotFoundException("运行没有快照: " + runId));
    return ApiResponse.ok(toCheckpointView(record, checkpoint));
  }

  /**
   * 058：读取某次运行的恢复前核对结论（只读）。
   *
   * <p>与 {@code /api/v1/runs/{runId}/checkpoints/latest} 同口径鉴权（未认证 401、无对象访问权 403、运行不存在
   * 404）。这里**只做判定、不执行恢复**： 端点自身不写快照、不写审计、不触发任何工具，重复调用结果稳定。
   *
   * <p>没有快照时按 057 的默认校验结论返回（{@code passed=false} + {@code RESUME_NO_CHECKPOINT}），而不是
   * 404——「运行存在但没有可恢复现场」本身 就是核对要回答的问题，用 200 给出结论比让前端区分 404 的两种含义更清楚。
   */
  @GetMapping("/api/v1/runs/{runId}/resume-verification")
  public ApiResponse<com.qualityos.web.api.dto.ResumeVerificationView> resumeVerification(
      @PathVariable String runId) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    RunRecord record = requireRun(runId);
    authorizer.requireRunAccess(principal, record, RunAction.READ);
    com.qualityos.core.checkpoint.RunCheckpoint latest =
        checkpointService == null ? null : checkpointService.latest(runId).orElse(null);
    com.qualityos.core.checkpoint.ResumeContext context =
        new com.qualityos.core.checkpoint.ResumeContext(
            runId,
            record.sessionId(),
            record.profileName(),
            latest,
            com.qualityos.core.checkpoint.ResumeState.of(latest),
            latest == null
                ? null
                : com.qualityos.core.checkpoint.CheckpointPayloadCodec.decode(latest.payloadJson()),
            checkpointService == null ? List.of() : checkpointService.pendingVerification(runId));
    return ApiResponse.ok(toResumeVerificationView(context));
  }

  private com.qualityos.web.api.dto.ResumeVerificationView toResumeVerificationView(
      com.qualityos.core.checkpoint.ResumeContext context) {
    com.qualityos.core.checkpoint.ResumePreflight.Decision decision = decide(context);
    List<com.qualityos.web.api.dto.ResumeVerificationView.CheckView> checks = checksOf(decision);
    if (decision.verdict()
        instanceof com.qualityos.core.checkpoint.verify.ResumeVerdict.Pass pass) {
      return view(
          context,
          true,
          null,
          null,
          null,
          null,
          pass.pendingVerificationCount(),
          checks,
          pass.verifiedCalls().stream().map(action -> action.toolCallId()).toList(),
          List.copyOf(pass.unconfirmedToolCallIds()));
    }
    if (decision.verdict()
        instanceof com.qualityos.core.checkpoint.verify.ResumeVerdict.Blocked blocked) {
      return view(
          context,
          false,
          blocked.reasonCode(),
          blocked.explanation(),
          blocked.impactScope(),
          blocked.remediation(),
          blocked.pendingVerificationCount(),
          checks,
          List.of(),
          List.of());
    }
    // 057 的默认校验没有逐项明细：结论照旧，但如实说明「本次没有核对项」。
    return view(
        context,
        decision.passed(),
        decision.reasonCode(),
        decision.detail(),
        decision.passed() ? null : "本次未执行任何工具；原任务进度仍保留在快照里",
        decision.passed() ? null : "按上述原因处理后重新发起恢复",
        decision.pendingVerificationCount(),
        checks,
        List.of(),
        List.of());
  }

  /**
   * 取得校验结论；任何"拿不到结论"的情形都翻译成一条拦下，而不是让端点 500 或误报通过。
   *
   * <p>未装配校验端口、校验抛异常、校验返回 null，三者对调用方的含义相同：**没法确认现场**，因此都按 fail-closed 处理。
   */
  private com.qualityos.core.checkpoint.ResumePreflight.Decision decide(
      com.qualityos.core.checkpoint.ResumeContext context) {
    com.qualityos.core.checkpoint.ResumePreflight preflight = resumePreflight;
    if (preflight == null) {
      return failure(
          com.qualityos.core.checkpoint.verify.ResumeReasonCodes.RESUME_UNAVAILABLE,
          "本次部署未启用恢复前核对，无法确认现场",
          "启用带核对能力的部署后再发起恢复，或改用新一轮对话");
    }
    try {
      com.qualityos.core.checkpoint.ResumePreflight.Decision decision = preflight.check(context);
      if (decision != null) {
        return decision;
      }
    } catch (RuntimeException failure) {
      // fail-closed：校验崩了不能当作通过，也绝不能把异常抛成 500 让调用方以为「服务坏了」。
      return failure(
          com.qualityos.core.checkpoint.verify.ResumeReasonCodes.VERIFIER_ERROR,
          "核对现场时发生异常，已按 fail-closed 暂停恢复",
          "稍后重试；如持续失败，请检查核对依赖的数据是否可读");
    }
    return failure(
        com.qualityos.core.checkpoint.verify.ResumeReasonCodes.VERIFIER_ERROR,
        "恢复前校验没有给出结论，已按 fail-closed 暂停恢复",
        "稍后重试；如持续失败，请检查恢复校验的装配");
  }

  /** 一条合成的拦截结论（未装配 / 异常 / 无结论共用）。 */
  private static com.qualityos.core.checkpoint.ResumePreflight.Decision failure(
      String reasonCode, String explanation, String remediation) {
    com.qualityos.core.checkpoint.verify.ResumeVerdict.Blocked blocked =
        new com.qualityos.core.checkpoint.verify.ResumeVerdict.Blocked(
            reasonCode, explanation, "本次未执行任何工具；原任务进度仍保留在快照里", remediation, List.of(), 0);
    return new com.qualityos.core.checkpoint.ResumePreflight.Decision(
        false, reasonCode, blocked.composedDetail(), 0, blocked);
  }

  private static List<com.qualityos.web.api.dto.ResumeVerificationView.CheckView> checksOf(
      com.qualityos.core.checkpoint.ResumePreflight.Decision decision) {
    if (decision.verdict() == null) {
      return List.of();
    }
    return decision.verdict().checks().stream()
        .map(
            check ->
                new com.qualityos.web.api.dto.ResumeVerificationView.CheckView(
                    check.name(), check.status().name(), check.detail()))
        .toList();
  }

  private static com.qualityos.web.api.dto.ResumeVerificationView view(
      com.qualityos.core.checkpoint.ResumeContext context,
      boolean passed,
      String reasonCode,
      String explanation,
      String impactScope,
      String remediation,
      int pendingVerificationCount,
      List<com.qualityos.web.api.dto.ResumeVerificationView.CheckView> checks,
      List<String> verifiedToolCalls,
      List<String> unconfirmedToolCalls) {
    return new com.qualityos.web.api.dto.ResumeVerificationView(
        context.runId(),
        context.sessionId(),
        context.profileName(),
        context.state().name(),
        passed,
        reasonCode,
        explanation,
        impactScope,
        remediation,
        pendingVerificationCount,
        checks,
        verifiedToolCalls,
        unconfirmedToolCalls);
  }

  /**
   * 057：列出某会话下可恢复的运行（只读），按最新快照时间倒序。
   *
   * <p>包含已收尾的运行（{@code resumable} 为 {@code NOT_RESUMABLE}），由前端决定是否置灰：列表如实反映「这个会话有哪些运行留下了快照」，
   * 而不是替调用方过滤掉「不能恢复」这层信息。
   */
  @GetMapping("/api/v1/sessions/{sessionId}/resumable-runs")
  public ApiResponse<List<com.qualityos.web.api.dto.ResumableRunView>> resumableRuns(
      @PathVariable String sessionId) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    Session session =
        sessionManager
            .get(sessionId)
            .orElseThrow(() -> new ResourceNotFoundException("会话不存在: " + sessionId));
    authorizer.requireSessionAccess(principal, session, SessionAction.READ);
    if (checkpointService == null) {
      return ApiResponse.ok(List.of());
    }
    return ApiResponse.ok(
        checkpointService.listResumable(sessionId).stream()
            .map(RunApiController::toResumableView)
            .toList());
  }

  private com.qualityos.web.api.dto.RunCheckpointView toCheckpointView(
      RunRecord record, com.qualityos.core.checkpoint.RunCheckpoint checkpoint) {
    com.qualityos.core.checkpoint.CheckpointPayload payload =
        com.qualityos.core.checkpoint.CheckpointPayloadCodec.decode(checkpoint.payloadJson());
    List<com.qualityos.web.api.dto.RunCheckpointView.TodoView> todos =
        payload == null
            ? List.of()
            : payload.todos().stream()
                .map(
                    todo ->
                        new com.qualityos.web.api.dto.RunCheckpointView.TodoView(
                            todo.content(), todo.status(), todo.activeForm()))
                .toList();
    List<com.qualityos.web.api.dto.RunCheckpointView.PendingCallView> pending =
        payload == null
            ? List.of()
            : payload.pendingToolCalls().stream()
                .map(
                    call ->
                        new com.qualityos.web.api.dto.RunCheckpointView.PendingCallView(
                            call.toolCallId(), call.toolName(), call.argumentsSummary()))
                .toList();
    List<com.qualityos.web.api.dto.RunCheckpointView.ConfirmedResultView> confirmed =
        payload == null
            ? List.of()
            : payload.confirmedResults().stream()
                .map(
                    result ->
                        new com.qualityos.web.api.dto.RunCheckpointView.ConfirmedResultView(
                            result.toolCallId(),
                            result.toolName(),
                            result.success(),
                            result.resultSummary()))
                .toList();
    List<com.qualityos.web.api.dto.RunCheckpointView.ToolActionView> actions =
        payload == null
            ? List.of()
            : payload.toolActions().stream()
                .map(
                    action ->
                        new com.qualityos.web.api.dto.RunCheckpointView.ToolActionView(
                            action.toolCallId(),
                            action.toolName(),
                            action.sideEffect().name(),
                            action.outcome().name()))
                .toList();
    com.qualityos.core.checkpoint.CheckpointPayload.ApprovalBindingSummary approval =
        payload == null ? null : payload.approvalBinding();
    return new com.qualityos.web.api.dto.RunCheckpointView(
        checkpoint.runId(),
        checkpoint.sessionId(),
        checkpoint.checkpointId(),
        checkpoint.version(),
        checkpoint.kind().name(),
        checkpoint.status().name(),
        checkpoint.terminalPhase() == null ? null : checkpoint.terminalPhase().name(),
        com.qualityos.core.checkpoint.ResumeState.of(checkpoint).name(),
        text(checkpoint.createdAt()),
        payload == null || payload.originalTask() == null ? null : payload.originalTask().preview(),
        payload == null ? 0 : payload.messageCount(),
        payload != null && payload.messagesTruncated(),
        todos,
        pending,
        confirmed,
        actions,
        payload == null ? 0L : payload.remainingActiveBudgetMs(),
        com.qualityos.core.checkpoint.CheckpointPayloadCodec.pendingVerificationItems(payload),
        payload == null ? null : payload.workspaceId(),
        approval == null
            ? null
            : new com.qualityos.web.api.dto.RunCheckpointView.ApprovalBindingView(
                approval.interactionId(),
                approval.logicalTarget(),
                approval.targetVersion(),
                approval.paramsSummary()));
  }

  private static com.qualityos.web.api.dto.ResumableRunView toResumableView(
      com.qualityos.core.checkpoint.ResumableRun run) {
    return new com.qualityos.web.api.dto.ResumableRunView(
        run.runId(),
        run.sessionId(),
        run.profileName(),
        run.latestVersion(),
        run.latestKind().name(),
        run.state().name(),
        run.lastTaskSummary(),
        run.pendingVerificationCount(),
        text(run.createdAt()),
        run.runStatus());
  }

  @PostMapping(
      path = "/api/v1/sessions/{id}/runs/stream",
      produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  public SseEmitter streamSession(
      @PathVariable String id,
      @RequestBody StartRunRequest request,
      HttpServletRequest httpRequest,
      HttpServletResponse response) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    java.util.List<String> mediaIds = request == null ? java.util.List.of() : request.mediaIds();
    String content =
        ApiConstraints.requireMessageOrMedia(
            request == null ? null : request.content(), mediaIds.size(), "消息");
    String bodyProject = request == null ? null : request.projectId();
    String bodyEnv = request == null ? null : request.env();
    try (ProjectContextHolder.Scope ignored =
        ProjectScopeRequestSupport.reconcile(
            httpRequest, bodyProject, bodyEnv, principal, enforced)) {
      Session session =
          sessionManager.get(id).orElseThrow(() -> new ResourceNotFoundException("会话不存在: " + id));
      authorizer.requireSessionAccess(principal, session, SessionAction.RUN);
      java.util.List<com.qualityos.core.media.ContentPart> images =
          mediaReferenceResolver.resolve(mediaIds, session.id(), principal);
      return start(session, content, "web_stream", principal, response, request, images);
    }
  }

  @PostMapping(
      path = "/api/v1/agents/{name}/session/runs/stream",
      produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  public SseEmitter streamAgentSession(
      @PathVariable String name,
      @RequestBody StartRunRequest request,
      HttpServletRequest httpRequest,
      HttpServletResponse response) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    if (!profileRegistry.exists(name)) {
      throw new ResourceNotFoundException("Agent 不存在: " + name);
    }
    java.util.List<String> mediaIds = request == null ? java.util.List.of() : request.mediaIds();
    String content =
        ApiConstraints.requireMessageOrMedia(
            request == null ? null : request.content(), mediaIds.size(), "消息");
    String bodyProject = request == null ? null : request.projectId();
    String bodyEnv = request == null ? null : request.env();
    try (ProjectContextHolder.Scope ignored =
        ProjectScopeRequestSupport.reconcile(
            httpRequest, bodyProject, bodyEnv, principal, enforced)) {
      // 与 AgentApiController 同口径：enforced 时写共享哨兵属主，local 时保持未保护，避免同一条固定会话
      // 在「流式入口」（硬编码保护）与「旧入口」（跟随模式）之间出现可见性翻转。
      Session session = AdminConsoleSession.open(sessionManager, name, enforced);
      authorizer.requireSessionAccess(principal, session, SessionAction.RUN);
      java.util.List<com.qualityos.core.media.ContentPart> images =
          mediaReferenceResolver.resolve(mediaIds, session.id(), principal);
      return start(session, content, "web_admin_stream", principal, response, request, images);
    }
  }

  /**
   * 068：同步运行入口 —— 拿完整结果再返回，结构化输出直接作为 JSON 节点消费。
   *
   * <p>鉴权与作用域口径与流式入口完全一致：未认证 401（{@code requireAuthenticated}），请求头与请求体作用域冲突 400、 越权 403（{@code
   * ProjectScopeRequestSupport.reconcile}），Agent 不存在 404。Schema 非法同样 400，且发生在任何
   * <b>运行受理与模型调用之前</b>（SC-002）。
   *
   * <p>结构化输出用尽纠偏时**不抛 500**：响应信封本身要能说明「这次运行失败且原因是 STRUCTURED_OUTPUT_INVALID」， 否则 CI
   * 得再解析一次错误响应才能拿到字段路径。
   */
  @PostMapping("/api/v1/runs")
  public ApiResponse<SyncRunView> runSync(
      @RequestBody SyncRunRequest request, HttpServletRequest httpRequest) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    if (agentCallExecutor == null) {
      throw new ResourceNotFoundException("本部署未启用同步运行入口");
    }
    String profileName =
        request == null || request.profile() == null ? "" : request.profile().strip();
    if (profileName.isEmpty()) {
      throw ProjectScopeViolationException.badRequest("INVALID_ARGUMENT", "profile 不能为空");
    }
    if (!profileRegistry.exists(profileName)) {
      throw new ResourceNotFoundException("Agent 不存在: " + profileName);
    }
    java.util.List<String> mediaIds = request.mediaIds();
    String content = ApiConstraints.requireMessageOrMedia(request.message(), mediaIds.size(), "消息");
    // 068：Schema 先于作用域与受理校验——非法声明零模型调用、零运行行。
    OutputSchemaSpec outputSchema = OutputSchemaRequest.resolve(request.outputSchema());
    try (ProjectContextHolder.Scope ignored =
        ProjectScopeRequestSupport.reconcile(
            httpRequest, request.projectId(), request.env(), principal, enforced)) {
      Session session = AdminConsoleSession.open(sessionManager, profileName, enforced);
      authorizer.requireSessionAccess(principal, session, SessionAction.RUN);
      java.util.List<com.qualityos.core.media.ContentPart> images =
          mediaReferenceResolver.resolve(mediaIds, session.id(), principal);
      AgentCallExecutor.SyncResult result =
          agentCallExecutor.runSync(session, content, "web_sync", outputSchema, images);
      return ApiResponse.ok(
          new SyncRunView(
              result.status(),
              result.terminalReason(),
              result.reply(),
              result.runId(),
              result.sessionId(),
              result.structuredOutput(),
              result.errorDetail().isEmpty() ? null : result.errorDetail()));
    }
  }

  /**
   * PRD-Q05：异步长任务受理 —— 提交即返回 {@code runId}，结果走回调。
   *
   * <p>响应码语义（契约 §1）：
   *
   * <ul>
   *   <li>{@code 202} 新受理（{@code RunStatus.ACCEPTED}）；
   *   <li>{@code 200} 同键同摘要的幂等重放，返回已有 {@code runId} 与当前状态；
   *   <li>{@code 409} 同键不同摘要（{@code ArtifactConflictException}）；
   *   <li>{@code 400} 缺 {@code Idempotency-Key}、超预算上限、非法回调头、作用域头体冲突；
   *   <li>{@code 403} 作用域越权或 {@code callbackUrl} 被沙箱拒绝；
   *   <li>{@code 429} 并发已满，带 {@code Retry-After}。
   * </ul>
   *
   * <p>校验顺序是刻意的：认证 → 幂等键与请求体白名单 → 作用域对账 → 预算 → 回调地址 → 受理。回调地址校验放在预算之后、 受理之前，保证「被沙箱拒绝的请求不会留下任何运行行」。
   */
  @PostMapping("/api/v1/runs/async")
  public ResponseEntity<ApiResponse<com.qualityos.web.api.dto.AsyncRunAcceptedView>> submitAsync(
      @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
      @RequestBody com.qualityos.web.api.dto.AsyncRunRequestView request,
      HttpServletRequest httpRequest,
      HttpServletResponse response) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    if (asyncRunService == null) {
      throw new ResourceNotFoundException("本部署未启用异步运行入口");
    }
    if (request == null) {
      throw new IllegalArgumentException("请求体不能为空");
    }
    String normalizedIdempotencyKey = requireIdempotencyKey(idempotencyKey);
    String profileName = request.profile() == null ? "" : request.profile().strip();
    if (profileName.isEmpty()) {
      throw new IllegalArgumentException("profile 不能为空");
    }
    if (!profileRegistry.exists(profileName)) {
      throw new ResourceNotFoundException("Agent 不存在: " + profileName);
    }
    String content = ApiConstraints.requireMessage(request.message(), "消息");
    Map<String, String> callbackHeaders = validateCallbackHeaders(request.callbackHeaders());
    // 068 的 Schema 校验先于受理：非法声明零运行行、零模型调用。
    com.qualityos.core.schema.OutputSchemaSpec outputSchema =
        com.qualityos.web.api.dto.OutputSchemaRequest.resolve(request.outputSchema());
    java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
    body.put("profile", profileName);
    body.put("message", content);
    body.put("timeoutSeconds", request.timeoutSeconds());
    body.put("maxIterations", request.maxIterations());
    body.put("callbackUrl", request.callbackUrl());
    body.put("callbackHeaders", new java.util.TreeMap<>(callbackHeaders));
    body.put("externalRef", request.externalRef());
    body.put("outputSchema", canonicalSchema(outputSchema));
    String requestHash = canonicalHash(body);
    try (ProjectContextHolder.Scope ignored =
        ProjectScopeRequestSupport.reconcile(
            httpRequest, request.projectId(), request.env(), principal, enforced)) {
      // PRD-Q05：回调地址在受理期就过沙箱（403），投递期还会再过一次。
      if (request.callbackUrl() != null && !request.callbackUrl().isBlank()) {
        requireCallbackAllowed(request.callbackUrl());
      }
      com.qualityos.core.run.AsyncRunRequest asyncRequest =
          new com.qualityos.core.run.AsyncRunRequest(
              normalizedIdempotencyKey,
              requestHash,
              profileName,
              content,
              request.timeoutSeconds(),
              request.maxIterations(),
              request.callbackUrl(),
              callbackHeaders,
              request.externalRef(),
              outputSchema);
      // 与同步 / 流式入口打开同一条固定控制台会话：异步与同步必须能互相看到对方的运行。
      Session session = AdminConsoleSession.open(sessionManager, profileName, enforced);
      authorizer.requireSessionAccess(principal, session, SessionAction.RUN);
      com.qualityos.core.run.AsyncRunSubmitResult result =
          asyncRunService.submit(session, asyncRequest, "web_async", null);
      response.setHeader("Cache-Control", "no-store");
      response.setHeader("X-Run-Id", result.runId());
      if (result.replayed()) {
        return ResponseEntity.ok(
            ApiResponse.ok(
                new com.qualityos.web.api.dto.AsyncRunAcceptedView(
                    result.runId(),
                    result.status().name(),
                    result.projectId(),
                    result.env(),
                    true)));
      }
      response.setHeader("Location", "/api/v1/runs/" + result.runId());
      return ResponseEntity.status(org.springframework.http.HttpStatus.ACCEPTED)
          .body(
              ApiResponse.ok(
                  new com.qualityos.web.api.dto.AsyncRunAcceptedView(
                      result.runId(),
                      result.status().name(),
                      result.projectId(),
                      result.env(),
                      false)));
    }
  }

  /**
   * 回调头白名单（契约 §1）：键名必须匹配 {@code ^X-Callback-[A-Za-z0-9-]+$}，最多 8 项，值 ≤ 256 字符且零 CR/LF。
   *
   * <p>拒绝而不是过滤：静默丢掉一个头会让调用方以为接收方拿到了它。
   */
  private static Map<String, String> validateCallbackHeaders(Map<String, String> raw) {
    if (raw == null || raw.isEmpty()) {
      return Map.of();
    }
    if (raw.size() > com.qualityos.core.run.AsyncRunRequest.MAX_CALLBACK_HEADERS) {
      throw new IllegalArgumentException(
          "callbackHeaders 最多 "
              + com.qualityos.core.run.AsyncRunRequest.MAX_CALLBACK_HEADERS
              + " 项");
    }
    Map<String, String> accepted = new java.util.LinkedHashMap<>();
    for (Map.Entry<String, String> entry : raw.entrySet()) {
      String name = entry.getKey() == null ? "" : entry.getKey().trim();
      String value = entry.getValue();
      if (value == null) {
        throw new IllegalArgumentException("callbackHeaders 的值不能为空");
      }
      if (!CALLBACK_HEADER_PATTERN.matcher(name).matches()) {
        throw new IllegalArgumentException("callbackHeaders 键名必须匹配 ^X-Callback-[A-Za-z0-9-]+$");
      }
      if (value.length()
          > com.qualityos.core.run.AsyncRunRequest.MAX_CALLBACK_HEADER_VALUE_LENGTH) {
        throw new IllegalArgumentException(
            "callbackHeaders 的值不能超过 "
                + com.qualityos.core.run.AsyncRunRequest.MAX_CALLBACK_HEADER_VALUE_LENGTH
                + " 个字符");
      }
      if (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
        throw new IllegalArgumentException("callbackHeaders 的值不允许包含 CR / LF");
      }
      accepted.put(name, value);
    }
    return java.util.Collections.unmodifiableMap(new java.util.TreeMap<>(accepted));
  }

  /** 幂等键：缺失 / 超长 / 非 ASCII 都在作用域与回调校验之前返回 400。 */
  private static String requireIdempotencyKey(String idempotencyKey) {
    if (idempotencyKey == null || idempotencyKey.isBlank()) {
      throw new IllegalArgumentException("缺少 Idempotency-Key 请求头");
    }
    if (idempotencyKey.length()
        > com.qualityos.core.run.AsyncRunRequest.MAX_IDEMPOTENCY_KEY_LENGTH) {
      throw new IllegalArgumentException(
          "Idempotency-Key 不能超过 "
              + com.qualityos.core.run.AsyncRunRequest.MAX_IDEMPOTENCY_KEY_LENGTH
              + " 个字符");
    }
    for (int i = 0; i < idempotencyKey.length(); i++) {
      char ch = idempotencyKey.charAt(i);
      if (ch < 0x21 || ch > 0x7E) {
        throw new IllegalArgumentException("Idempotency-Key 必须是 1–128 位 ASCII 字符");
      }
    }
    return idempotencyKey;
  }

  /** 幂等摘要里的结构化输出声明：用解析后的规格字段（含默认值），保证等价声明得到同一摘要。 */
  private static java.util.Map<String, Object> canonicalSchema(
      com.qualityos.core.schema.OutputSchemaSpec schema) {
    if (schema == null) {
      return null;
    }
    java.util.Map<String, Object> canonical = new java.util.LinkedHashMap<>();
    canonical.put("name", schema.name());
    canonical.put("schemaVersion", schema.schemaVersion());
    canonical.put("jsonSchema", schema.jsonSchema());
    canonical.put("strict", schema.strict());
    canonical.put("maxRepairAttempts", schema.maxRepairAttempts());
    return canonical;
  }

  /** 受理期沙箱校验：沙箱拒绝 → 403；未装配校验器时按 fail-closed 处理。 */
  private void requireCallbackAllowed(String callbackUrl) {
    if (webhookUrlValidator == null) {
      throw new com.qualityos.core.webhook.WebhookSandboxDeniedException("本部署未装配回调地址校验器，拒绝任何回调地址");
    }
    webhookUrlValidator.validate(callbackUrl);
  }

  /** 请求体规范化摘要：只喂语义字段（不含作用域与头），同键改作用域不该被当成「同一请求」。 */
  private String canonicalHash(Map<String, Object> body) {
    try {
      byte[] canonical = objectMapper.writeValueAsBytes(body);
      java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
      byte[] hash = digest.digest(canonical);
      StringBuilder hex = new StringBuilder(hash.length * 2);
      for (byte value : hash) {
        hex.append(Character.forDigit((value >> 4) & 0xF, 16));
        hex.append(Character.forDigit(value & 0xF, 16));
      }
      return hex.toString();
    } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
      throw new IllegalStateException("请求摘要计算失败", failure);
    } catch (java.security.NoSuchAlgorithmException failure) {
      throw new IllegalStateException("SHA-256 不可用", failure);
    }
  }

  @GetMapping(path = "/api/v1/runs/{runId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  public SseEmitter events(@PathVariable String runId, HttpServletResponse response) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    RunRecord record = requireRun(runId);
    authorizer.requireRunAccess(principal, record, RunAction.SUBSCRIBE);
    prepareHeaders(response, record.runId());
    SseEmitter emitter = new SseEmitter(0L);
    if (record.status().isTerminal()) {
      try {
        emitter.send(frame(coordinator.terminalSnapshot(record)));
        emitter.complete();
      } catch (IOException ex) {
        emitter.completeWithError(ex);
      }
      return emitter;
    }
    SsePump pump = new SsePump(emitter, bus.queueCapacity(), objectMapper);
    AutoCloseable subscription = bus.subscribe(runId, pump);
    pump.onClose(subscription);
    executor.submit(pump);
    return emitter;
  }

  @GetMapping("/api/v1/runs/{runId}")
  public ApiResponse<RunStatusView> status(@PathVariable String runId) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    RunRecord record = requireRun(runId);
    authorizer.requireRunAccess(principal, record, RunAction.READ);
    return ApiResponse.ok(toStatus(record));
  }

  /** 022：页面刷新 / 断线重连后查询会话当前是否有等待中的运行。 */
  @GetMapping("/api/v1/sessions/{id}/waiting")
  public ApiResponse<com.qualityos.web.api.dto.WaitingRunView> waiting(@PathVariable String id) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    Session session =
        sessionManager.get(id).orElseThrow(() -> new ResourceNotFoundException("会话不存在: " + id));
    authorizer.requireSessionAccess(principal, session, SessionAction.READ);
    return ApiResponse.ok(
        coordinator
            .waitingForSession(id)
            .map(run -> new com.qualityos.web.api.dto.WaitingRunView(run.runId(), run.requestId()))
            .orElse(null));
  }

  @GetMapping("/api/v1/runs/{runId}/audit")
  public ApiResponse<RunAuditView> audit(@PathVariable String runId) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    RunRecord record = requireRun(runId);
    authorizer.requireRunAccess(principal, record, RunAction.READ);
    RunAuditReader.RunAuditSnapshot snapshot = auditReader.readByRunId(runId);
    return ApiResponse.ok(
        new RunAuditView(
            record.runId(),
            record.sessionId(),
            record.traceId(),
            snapshot.llmCalls().stream().map(RunApiController::toLlm).toList(),
            snapshot.toolInvocations().stream().map(RunApiController::toTool).toList()));
  }

  /**
   * 047：按需读取某次运行的上下文取舍诊断。
   *
   * <p>鉴权与 {@code /api/v1/runs/{runId}} 同口径（未认证 401、无权 403、运行不存在 404）。诊断在进程内暂存、默认关闭：
   * 开关关闭或该运行没有留下诊断时返回 200 + 空 {@code turns}，不伪造数据。
   */
  @GetMapping("/api/v1/runs/{runId}/context-diagnostics")
  public ApiResponse<com.qualityos.web.api.dto.ContextDiagnosticsView> contextDiagnostics(
      @PathVariable String runId) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    RunRecord record = requireRun(runId);
    authorizer.requireRunAccess(principal, record, RunAction.READ);
    if (contextDiagnosticsStore == null) {
      throw new ResourceNotFoundException("本次部署未启用上下文诊断: " + runId);
    }
    return ApiResponse.ok(
        contextDiagnosticsStore
            .find(runId)
            .map(
                snapshot ->
                    com.qualityos.web.api.dto.ContextDiagnosticsView.from(
                        snapshot, contextDiagnosticsStore.enabled()))
            .orElseGet(
                () ->
                    new com.qualityos.web.api.dto.ContextDiagnosticsView(
                        record.runId(),
                        record.sessionId(),
                        contextDiagnosticsStore.enabled(),
                        List.of())));
  }

  @PostMapping("/api/v1/runs/{runId}/cancel")
  public ApiResponse<RunCancelView> cancel(@PathVariable String runId) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    RunRecord record = requireRun(runId);
    authorizer.requireRunAccess(principal, record, RunAction.CANCEL);
    RunCoordinator.CancelOutcome outcome = coordinator.cancel(runId);
    RunRecord updated = outcome.record();
    if (outcome.cancelAccepted() && interactionService != null) {
      interactionService.onRunCancelled(runId, principal.id());
    }
    return ApiResponse.ok(
        new RunCancelView(
            updated.runId(),
            updated.status().name(),
            outcome.cancelAccepted(),
            outcome.alreadyTerminal(),
            updated.terminalReason(),
            text(updated.finishedAt())));
  }

  private SseEmitter start(
      Session session,
      String content,
      String entryPoint,
      Principal principal,
      HttpServletResponse response,
      StartRunRequest request,
      java.util.List<com.qualityos.core.media.ContentPart> images) {
    boolean interactive = request != null && Boolean.TRUE.equals(request.interactive());
    if (interactive && !enforced) {
      throw new com.qualityos.core.security.ForbiddenException("本地模式不支持交互运行");
    }
    // 068：Schema 必须先校验再受理——非法声明不允许留下 ACCEPTED 行，更不允许发生任何模型调用。
    OutputSchemaSpec outputSchema =
        OutputSchemaRequest.resolve(request == null ? null : request.outputSchema());
    var waiting = coordinator.waitingForSession(session.id());
    if (waiting.isPresent()) {
      RunCoordinator.WaitingRun run = waiting.get();
      throw new SessionBusyException(session.id(), run.runId(), run.requestId());
    }
    Duration waitTimeout =
        InteractionWaitTimeouts.resolve(
            interactive, request == null ? null : request.waitTimeoutSeconds(), interactionPolicy);
    String owner = principal.isAuthenticated() ? principal.id() : null;
    String runId =
        coordinator.accept(
            new RunCoordinator.Request(
                session.id(),
                session.profileName(),
                entryPoint,
                RunMode.NORMAL,
                owner,
                TraceContext.traceId(),
                null,
                null,
                interactive,
                waitTimeout,
                interactionPolicy));
    prepareHeaders(response, runId);
    SseEmitter emitter = new SseEmitter(0L);
    SsePump pump = new SsePump(emitter, bus.queueCapacity(), objectMapper);
    AutoCloseable subscription = bus.subscribe(runId, pump);
    pump.onClose(subscription);
    coordinator.publishAccepted(runId);
    executor.submit(pump);
    com.qualityos.core.run.RunContext runContext = coordinator.context(runId);
    try (com.qualityos.core.run.RunContext.Scope ignored =
        com.qualityos.core.run.RunContext.open(runContext)) {
      if (outputSchema != null) {
        runContext.outputSchema(outputSchema);
      }
      executor.submit(
          () -> {
            try {
              agentService.process(session, content, images);
            } catch (RuntimeException ex) {
              // 失败终态由 AgentService 写入。这里吞掉是为了不让执行器再打一条未处理异常。
            }
          });
    }
    return emitter;
  }

  private RunRecord requireRun(String runId) {
    return coordinator.find(runId).orElseThrow(() -> new ResourceNotFoundException("运行不存在"));
  }

  private static void prepareHeaders(HttpServletResponse response, String runId) {
    response.setHeader("X-Run-Id", runId);
    response.setHeader("Cache-Control", "no-cache, no-transform");
    response.setHeader("X-Accel-Buffering", "no");
  }

  private static String text(java.time.Instant instant) {
    return instant == null ? null : instant.toString();
  }

  private org.springframework.web.servlet.mvc.method.annotation.SseEmitter.SseEventBuilder frame(
      RunEvent event) throws IOException {
    return SseEmitter.event()
        .id(Long.toString(event.seq()))
        .name(event.type().name())
        .data(objectMapper.writeValueAsString(event));
  }

  private RunStatusView toStatus(RunRecord record) {
    return new RunStatusView(
        record.runId(),
        record.sessionId(),
        record.parentRunId(),
        record.profileName(),
        record.entryPoint(),
        record.traceId(),
        record.status().name(),
        record.status().isTerminal(),
        record.terminalReason(),
        record.errorMessage(),
        record.partialOutputIncomplete(),
        record.lastSeq(),
        text(record.acceptedAt()),
        text(record.startedAt()),
        text(record.deadlineAt()),
        text(record.finishedAt()),
        record.waitingRequestId(),
        coordinator.activeElapsedMs(record.runId()),
        summaryOf(record.runId()));
  }

  /** 035：运行摘要。审计读取失败不让状态查询整体失败——摘要退化为 {@code null}，状态字段照常返回。 */
  private RunSummaryView summaryOf(String runId) {
    try {
      return RunSummaryView.from(summaryReader.readByRunId(runId));
    } catch (RuntimeException unavailable) {
      return null;
    }
  }

  private static LlmCallAuditView toLlm(RunAuditReader.LlmCallAuditRecord call) {
    Integer prompt = call.usage() == null ? null : call.usage().promptTokens();
    Integer completion = call.usage() == null ? null : call.usage().completionTokens();
    Integer total = call.usage() == null ? null : call.usage().totalTokens();
    return new LlmCallAuditView(
        call.id(),
        call.runId(),
        call.runAssociationAvailable(),
        call.attemptIndex(),
        call.provider(),
        call.model(),
        prompt,
        completion,
        total,
        call.success(),
        call.errorMessage(),
        call.durationMs(),
        text(call.createdAt()));
  }

  private static ToolInvocationAuditView toTool(RunAuditReader.ToolInvocationAuditRecord call) {
    return new ToolInvocationAuditView(
        call.id(),
        call.runId(),
        call.runAssociationAvailable(),
        call.toolCallId(),
        call.executionMode(),
        call.toolName(),
        call.success(),
        call.errorMessage(),
        call.durationMs(),
        text(call.createdAt()),
        call.inputMinimized(),
        call.inputSummary());
  }

  /** 有界队列把事件写进 SSE。断线只关闭自己。 */
  static final class SsePump implements Runnable, RunEventSubscriber {

    private final SseEmitter emitter;
    private final ArrayBlockingQueue<RunEvent> queue;
    private final ObjectMapper objectMapper;
    private volatile boolean closed;
    private AutoCloseable subscription;

    SsePump(SseEmitter emitter, int capacity, ObjectMapper objectMapper) {
      this.emitter = emitter;
      this.queue = new ArrayBlockingQueue<>(Math.max(capacity, 1));
      this.objectMapper = objectMapper;
    }

    void onClose(AutoCloseable subscription) {
      this.subscription = subscription;
      emitter.onCompletion(this::closeQuietly);
      emitter.onTimeout(this::closeQuietly);
      emitter.onError(error -> closeQuietly());
    }

    @Override
    public boolean offer(RunEvent event) {
      if (closed) {
        return false;
      }
      return queue.offer(event);
    }

    @Override
    public void closeOnOverflow() {
      closed = true;
      emitter.complete();
    }

    @Override
    public void close() {
      closed = true;
    }

    @Override
    public void run() {
      while (!closed) {
        try {
          RunEvent event = queue.poll(1, TimeUnit.SECONDS);
          if (event == null) {
            continue;
          }
          emitter.send(
              SseEmitter.event()
                  .id(Long.toString(event.seq()))
                  .name(event.type().name())
                  .data(objectMapper.writeValueAsString(event)));
          if (event.type() == RunEventType.RUN_TERMINAL) {
            emitter.complete();
            closeQuietly();
            return;
          }
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          closeQuietly();
          return;
        } catch (IOException | IllegalStateException ex) {
          closeQuietly();
          return;
        }
      }
    }

    private void closeQuietly() {
      closed = true;
      AutoCloseable current = subscription;
      if (current == null) {
        return;
      }
      try {
        current.close();
      } catch (Exception closeError) {
        closed = true;
      }
    }
  }
}
