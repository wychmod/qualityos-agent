package com.qualityos.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.qualityos.core.filechange.FileRollbackService;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.profile.ProfileContext;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.provider.ToolCallRequest;
import com.qualityos.core.run.CancellationToken;
import com.qualityos.core.run.RunContext;
import com.qualityos.core.run.RunMode;
import com.qualityos.core.run.RuntimeContextSnapshot;
import com.qualityos.core.schema.OutputSchemaSpec;
import com.qualityos.core.schema.QaSchemaCatalog;
import com.qualityos.core.schema.StructuredOutputValidationResult;
import com.qualityos.core.schema.StructuredOutputValidator;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.tool.ToolExecutor;
import com.qualityos.core.tool.ToolGrant;
import com.qualityos.core.tool.ToolResult;
import com.qualityos.core.trace.TraceContext;
import com.qualityos.core.webhook.WebhookDelivery;
import com.qualityos.core.webhook.WebhookDeliveryStatus;
import com.qualityos.core.webhook.WebhookDeliveryStore;
import com.qualityos.core.webhook.WebhookSandboxDeniedException;
import com.qualityos.core.webhook.WebhookUrlValidator;
import com.qualityos.core.workflow.RetryLoopEdgeSpec;
import com.qualityos.core.workflow.WorkflowDefinition;
import com.qualityos.core.workflow.WorkflowEdgeSpec;
import com.qualityos.core.workflow.WorkflowEngine;
import com.qualityos.core.workflow.WorkflowNodeExecution;
import com.qualityos.core.workflow.WorkflowNodeSpec;
import com.qualityos.core.workflow.WorkflowNodeStatus;
import com.qualityos.core.workflow.WorkflowNodeType;
import com.qualityos.core.workflow.WorkflowNotFoundException;
import com.qualityos.core.workflow.WorkflowRun;
import com.qualityos.core.workflow.WorkflowRunDetail;
import com.qualityos.core.workflow.WorkflowStartRequest;
import com.qualityos.core.workflow.WorkflowStatus;
import com.qualityos.core.workflow.WorkflowStore;
import com.qualityos.core.workflow.WorkflowValidationException;
import com.qualityos.core.workflow.WorkflowVars;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 确定性工作流执行器。普通边无环，有界重试单独计数，并行分支用虚拟线程和信号量。 */
public final class DefaultWorkflowEngine implements WorkflowEngine, AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(DefaultWorkflowEngine.class);
  private static final int MAX_WEBHOOK_ATTEMPTS = 5;
  private static final int DEFAULT_LIST_LIMIT = 50;
  private static final long POLL_MS = 25L;

  /** 确定性工具节点默认白名单：与六条内置流水线使用的工具一致；其他工具默认拒绝。 */
  public static final Set<String> DEFAULT_ALLOWED_TOOLS =
      Set.of(
          "shell",
          "git.diff",
          "search_qa_knowledge",
          "case.find_duplicates",
          "case.save_draft",
          "browser.snapshot");

  private final WorkflowStore store;
  private final WorkflowDocuments documents;
  private final WorkflowGraphValidator validator;
  private final ToolExecutor toolExecutor;
  private final WorkflowAgentInvoker agents;
  private final WorkflowChildRunCanceller canceller;
  private final FileRollbackService rollback;
  private final WebhookDeliveryStore webhooks;
  private final WebhookUrlValidator webhookValidator;
  private final Clock clock;
  private final ExecutorService asyncPool;
  private final ConditionExpressionEvaluator evaluator = new ConditionExpressionEvaluator();
  private final TemplateSubstitutor substitutor = new TemplateSubstitutor();
  private final ObjectMapper mapper = new ObjectMapper();
  private final QaSchemaCatalog schemas = QaSchemaCatalog.shared();
  private final ConcurrentHashMap<String, RunControl> controls = new ConcurrentHashMap<>();
  private final Set<String> allowedTools;
  private final Thread watchdog;
  private volatile boolean open = true;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：存储、执行器和回退服务是注入的共享协作者，本类不把它们返回给调用方。" + "撤销条件：新增暴露这些字段的 getter。")
  public DefaultWorkflowEngine(
      WorkflowStore store,
      WorkflowDocuments documents,
      WorkflowGraphValidator validator,
      ToolExecutor toolExecutor,
      WorkflowAgentInvoker agents,
      WorkflowChildRunCanceller canceller,
      FileRollbackService rollback,
      WebhookDeliveryStore webhooks,
      WebhookUrlValidator webhookValidator,
      Clock clock) {
    this(
        store,
        documents,
        validator,
        toolExecutor,
        agents,
        canceller,
        rollback,
        webhooks,
        webhookValidator,
        clock,
        DEFAULT_ALLOWED_TOOLS);
  }

  /** 可配置工具白名单的装配：空集合表示拒绝所有确定性工具节点。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：存储、执行器和回退服务是注入的共享协作者，本类不把它们返回给调用方。" + "撤销条件：新增暴露这些字段的 getter。")
  public DefaultWorkflowEngine(
      WorkflowStore store,
      WorkflowDocuments documents,
      WorkflowGraphValidator validator,
      ToolExecutor toolExecutor,
      WorkflowAgentInvoker agents,
      WorkflowChildRunCanceller canceller,
      FileRollbackService rollback,
      WebhookDeliveryStore webhooks,
      WebhookUrlValidator webhookValidator,
      Clock clock,
      Set<String> allowedTools) {
    this.store = Objects.requireNonNull(store, "store");
    this.documents = documents == null ? new WorkflowDocuments() : documents;
    this.validator = Objects.requireNonNull(validator, "validator");
    this.toolExecutor = toolExecutor;
    this.agents = agents;
    this.canceller = canceller;
    this.rollback = rollback;
    this.webhooks = webhooks;
    this.webhookValidator = webhookValidator;
    this.clock = clock == null ? Clock.systemUTC() : clock;
    this.allowedTools = allowedTools == null ? DEFAULT_ALLOWED_TOOLS : Set.copyOf(allowedTools);
    this.asyncPool = newVirtualPool();
    reconcileOnStartup();
    this.watchdog =
        Thread.ofVirtual().name("qualityos-workflow-watchdog").start(this::watchdogLoop);
  }

  @Override
  public void close() {
    open = false;
    if (watchdog != null) {
      watchdog.interrupt();
    }
    for (RunControl control : controls.values()) {
      control.stopped.set(true);
      control.interruptWorkers();
      Future<?> task = control.asyncTask;
      if (task != null && task.cancel(true)) {
        LOG.debug("workflow async task cancelled");
      }
    }
    asyncPool.close();
  }

  /** 启动对账：把上次进程遗留的 PENDING/RUNNING 运行收敛为失败，允许后续 resume 续跑。 */
  public int reconcileOnStartup() {
    List<WorkflowRun> stale;
    try {
      stale = store.listNonTerminalRuns();
    } catch (RuntimeException failure) {
      LOG.warn("workflow startup reconcile scan failed: {}", safe(failure.getMessage()));
      return 0;
    }
    int reconciled = 0;
    for (WorkflowRun run : stale) {
      if (run == null || run.status().terminal()) {
        continue;
      }
      RunControl control = new RunControl();
      control.stopped.set(true);
      WorkflowRun done =
          terminateRun(
              run.workflowRunId(),
              WorkflowStatus.FAILED,
              "RESTART_INTERRUPTED",
              run.outputJson(),
              control,
              WorkflowNodeStatus.FAILED,
              "RESTART_INTERRUPTED",
              false);
      if (done != null && done.status() == WorkflowStatus.FAILED) {
        reconciled = reconciled + 1;
      }
    }
    if (reconciled > 0) {
      LOG.info("workflow startup reconciled orphaned runs: count={}", reconciled);
    }
    return reconciled;
  }

  private void watchdogLoop() {
    while (open) {
      try {
        Thread.sleep(POLL_MS);
        sweepTimedOutRuns();
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        return;
      } catch (RuntimeException failure) {
        LOG.warn(
            "workflow watchdog scan failed (continue next round): {}", safe(failure.getMessage()));
      }
    }
  }

  private void sweepTimedOutRuns() {
    for (RunControl control : controls.values()) {
      if (control.stopped.get()) {
        continue;
      }
      WorkflowRun run;
      try {
        run = store.findRun(control.runId).orElse(null);
      } catch (RuntimeException failure) {
        LOG.debug("workflow watchdog run lookup failed: {}", safe(failure.getMessage()));
        continue;
      }
      if (run == null || run.status().terminal()) {
        control.stopped.set(true);
        continue;
      }
      if (timedOut(run)) {
        stopForTimeout(run.workflowRunId(), control);
      }
    }
  }

  @Override
  public WorkflowDefinition register(String projectId, String document, boolean checkAgentExists) {
    boolean builtin = WorkflowDocuments.BUILTIN_PROJECT.equals(projectId);
    WorkflowDefinition parsed = documents.parse(projectId, document, builtin);
    validator.validate(parsed, checkAgentExists);
    store.saveDefinition(parsed);
    return parsed;
  }

  @Override
  public List<WorkflowDefinition> listDefinitions(String projectId) {
    return store.listDefinitions(blankProject(projectId));
  }

  @Override
  public WorkflowRunDetail start(WorkflowStartRequest request) {
    if (request == null || request.workflowName() == null || request.workflowName().isBlank()) {
      throw new WorkflowValidationException("工作流名称不能为空");
    }
    ProjectContext scope = ProjectContext.ofOrDefault(request.projectId(), request.env());
    WorkflowDefinition definition =
        store
            .findDefinition(scope.projectId(), request.workflowName())
            .map(documents::hydrate)
            .orElseThrow(() -> new WorkflowNotFoundException("工作流不存在: " + request.workflowName()));
    validator.validate(definition, false);
    validator.validateAgents(definition, request.varsJson());
    String callback = blankToNull(request.callbackUrl());
    if (callback != null) {
      if (webhookValidator == null) {
        throw new WebhookSandboxDeniedException("本部署未装配回调地址校验器，拒绝任何回调地址");
      }
      webhookValidator.validate(callback);
    }
    Instant now = clock.instant();
    String runId = ident("wfr");
    WorkflowRun run =
        new WorkflowRun(
            runId,
            definition.name(),
            definition.version(),
            scope.projectId(),
            scope.env(),
            traceOf(request),
            WorkflowStatus.RUNNING,
            null,
            WorkflowVars.withResumeCount(request.varsJson(), 0),
            null,
            callback,
            budgetTokens(request, definition),
            budgetTimeout(request, definition),
            0,
            0,
            0,
            0,
            now,
            null);
    store.saveRun(run);
    RunControl control = freshControl(runId);
    if (request.async()) {
      RuntimeContextSnapshot snapshot = RuntimeContextSnapshot.capture();
      control.asyncTask = asyncPool.submit(snapshot.wrapRunnable(() -> drive(runId)));
      return detail(runId);
    }
    drive(runId);
    return detail(runId);
  }

  @Override
  public WorkflowRunDetail getRun(String workflowRunId) {
    requireRun(workflowRunId);
    return detail(workflowRunId);
  }

  @Override
  public List<WorkflowRun> listRuns(
      String projectId, String env, String status, String workflowName, int limit) {
    ProjectContext scope = ProjectContext.ofOrDefault(projectId, env);
    int capped = limit < 1 ? DEFAULT_LIST_LIMIT : limit;
    return store.listRuns(
        scope.projectId(), scope.env(), blankToNull(status), blankToNull(workflowName), capped);
  }

  @Override
  public WorkflowRunDetail cancel(String workflowRunId) {
    WorkflowRun run = requireRun(workflowRunId);
    if (run.status().terminal()) {
      return detail(workflowRunId);
    }
    RunControl control = control(workflowRunId);
    stopForCancel(workflowRunId, control);
    return detail(workflowRunId);
  }

  @Override
  public WorkflowRunDetail resume(String workflowRunId) {
    WorkflowRun run = requireRun(workflowRunId);
    if (run.status() == WorkflowStatus.SUCCEEDED) {
      return detail(workflowRunId);
    }
    if (!run.status().terminal()) {
      throw new WorkflowValidationException("运行尚未结束，不能续跑");
    }
    RunControl previous = controls.remove(workflowRunId);
    if (previous != null) {
      previous.stopped.set(true);
      previous.token.cancel(CancellationToken.Cause.USER_CANCELLED);
      previous.interruptWorkers();
    }
    boolean saved = false;
    RunControl control = freshControl(workflowRunId);
    control.stateLock.lock();
    try {
      WorkflowRun current = store.findRun(workflowRunId).orElse(run);
      if (current.status().terminal()) {
        int nextCount = current.resumeCount() + 1;
        store.saveRun(
            new WorkflowRun(
                current.workflowRunId(),
                current.workflowName(),
                current.workflowVersion(),
                current.projectId(),
                current.env(),
                current.traceId(),
                WorkflowStatus.RUNNING,
                null,
                WorkflowVars.withResumeCount(current.varsJson(), nextCount),
                current.outputJson(),
                current.callbackUrl(),
                current.maxTotalTokens(),
                current.maxTimeoutSeconds(),
                current.promptTokens(),
                current.completionTokens(),
                current.cacheReadTokens(),
                nextCount,
                current.startedAt(),
                null));
        saved = true;
      }
    } finally {
      control.stateLock.unlock();
    }
    if (!saved) {
      return detail(workflowRunId);
    }
    drive(workflowRunId);
    return detail(workflowRunId);
  }

  private void drive(String runId) {
    RunControl control = control(runId);
    if (control.stopped.get()) {
      return;
    }
    control.attach(Thread.currentThread());
    try {
      WorkflowRun run = requireRun(runId);
      ProjectContext scope = ProjectContext.ofOrDefault(run.projectId(), run.env());
      try (ProjectContextHolder.Scope ignored = ProjectContextHolder.open(scope)) {
        walk(runId, control);
      }
    } catch (RuntimeException failure) {
      if (control.stopped.get()) {
        return;
      }
      LOG.debug("workflow drive failed: {}", safe(failure.getMessage()));
      WorkflowRun run = store.findRun(runId).orElse(null);
      if (run != null && !run.status().terminal()) {
        finish(run, WorkflowStatus.FAILED, "运行失败", run.outputJson());
      }
    } finally {
      control.detach(Thread.currentThread());
      Thread.interrupted();
    }
  }

  private void walk(String runId, RunControl control) {
    WorkflowRun run = requireRun(runId);
    WorkflowDefinition definition = loadDefinition(run);
    Map<String, JsonNode> outputs = new HashMap<>(definition.nodes().size() + 1);
    Set<String> skip = succeededNodes(runId, outputs);
    Map<String, Integer> retries = new HashMap<>(definition.retryEdges().size() + 1);
    String cursor = definition.entryNode();
    String lastOutput = run.outputJson();
    while (cursor != null) {
      run = requireRun(runId);
      if (control.stopped.get()) {
        return;
      }
      if (control.cancelled.get()) {
        stopForCancel(runId, control);
        return;
      }
      if (timedOut(run)) {
        stopForTimeout(runId, control);
        return;
      }
      if (overBudget(run)) {
        finish(run, WorkflowStatus.BUDGET_EXCEEDED, "budget exceeded", lastOutput);
        skipRemaining(definition, runId);
        return;
      }
      cursor = advance(definition, cursor, skip, outputs);
      if (cursor == null) {
        finish(run, WorkflowStatus.SUCCEEDED, null, lastOutput);
        return;
      }
      WorkflowNodeSpec node = definition.node(cursor);
      Step step = execute(run, definition, node, outputs, control);
      if (control.stopped.get()) {
        return;
      }
      run = addTokens(requireRun(runId), step);
      if (step.outputJson() != null) {
        lastOutput = step.outputJson();
        outputs.put(node.id(), readTree(step.outputJson()));
      }
      run = withOutput(run, lastOutput);
      persistRun(control, run);
      if (step.status() != WorkflowNodeStatus.SUCCEEDED) {
        finish(run, statusOf(step.status()), step.error(), lastOutput);
        skipRemaining(definition, runId);
        return;
      }
      if (overBudget(requireRun(runId))) {
        finish(requireRun(runId), WorkflowStatus.BUDGET_EXCEEDED, "budget exceeded", lastOutput);
        skipRemaining(definition, runId);
        return;
      }
      Route route = route(definition, node, outputs.get(node.id()), retries, control, true);
      if (route.exhausted()) {
        if (route.rollback()) {
          rollbackHeal(control);
        }
        finish(requireRun(runId), WorkflowStatus.FAILED, "retry exhausted", lastOutput);
        skipRemaining(definition, runId);
        return;
      }
      if (route.next() == null) {
        finish(requireRun(runId), WorkflowStatus.SUCCEEDED, null, lastOutput);
        return;
      }
      cursor = route.next();
    }
  }

  private Step execute(
      WorkflowRun run,
      WorkflowDefinition definition,
      WorkflowNodeSpec node,
      Map<String, JsonNode> outputs,
      RunControl control) {
    int attempt = attemptOf(run.workflowRunId(), node.id());
    Instant started = clock.instant();
    String executionId = ident("wfx");
    WorkflowNodeExecution running =
        execution(
            executionId,
            run,
            node,
            attempt,
            WorkflowNodeStatus.RUNNING,
            null,
            null,
            null,
            null,
            0,
            0,
            0,
            started,
            null);
    control.stateLock.lock();
    try {
      if (control.stopped.get()) {
        return new Step(WorkflowNodeStatus.CANCELLED, null, "cancelled", 0, 0, 0);
      }
      store.saveNodeExecution(running);
    } finally {
      control.stateLock.unlock();
    }
    try {
      if (control.token.isCancelled()) {
        return complete(
            control,
            running,
            WorkflowNodeStatus.CANCELLED,
            null,
            cancelledReason(control),
            0,
            0,
            0,
            started);
      }
      if (node.type() == WorkflowNodeType.PARALLEL_BRANCH_NODE) {
        return runParallel(run, definition, node, outputs, control, running, started);
      }
      if (node.type() == WorkflowNodeType.CONDITION_GATE_NODE) {
        JsonNode incoming = incoming(definition, node, outputs);
        String json = writeJson(incoming);
        return complete(
            control, running, WorkflowNodeStatus.SUCCEEDED, json, null, 0, 0, 0, started);
      }
      if (node.type() == WorkflowNodeType.DETERMINISTIC_TOOL_NODE) {
        return runTool(run, node, outputs, control, running, started);
      }
      return runAgent(run, node, outputs, control, running, started);
    } catch (RuntimeException failure) {
      if (control.stopped.get()) {
        return new Step(WorkflowNodeStatus.CANCELLED, null, cancelledReason(control), 0, 0, 0);
      }
      LOG.debug("workflow node failed: {}", safe(failure.getMessage()));
      return complete(
          control,
          running,
          WorkflowNodeStatus.FAILED,
          null,
          safe(failure.getMessage()),
          0,
          0,
          0,
          started);
    }
  }

  private Step runTool(
      WorkflowRun run,
      WorkflowNodeSpec node,
      Map<String, JsonNode> outputs,
      RunControl control,
      WorkflowNodeExecution running,
      Instant started) {
    if (toolExecutor == null) {
      return complete(
          control, running, WorkflowNodeStatus.FAILED, null, "未装配工具执行器", 0, 0, 0, started);
    }
    if (node.toolName() == null || !allowedTools.contains(node.toolName())) {
      return complete(
          control,
          running,
          WorkflowNodeStatus.FAILED,
          null,
          "[DENIED:WORKFLOW_TOOL_NOT_ALLOWED] 工作流未授权工具：" + node.toolName(),
          0,
          0,
          0,
          started);
    }
    if (control.token.isCancelled()) {
      return stoppedStep(control, running);
    }
    JsonNode vars = readTree(WorkflowVars.userVars(run.varsJson()));
    String args = node.toolArgsJson() == null ? "{}" : node.toolArgsJson();
    String substituted = substitutor.applyText(args, outputs, vars);
    ToolGrant grant = new ToolGrant(Set.of(node.toolName()), Set.of(), Set.of(), Set.of());
    RunContext workflowContext = toolRunContext(run, control, grant);
    Bounded<ToolResult> bounded =
        callWithBounds(
            run,
            control,
            "wf-tool-" + run.workflowRunId(),
            () -> invokeTool(workflowContext, running, node, substituted, grant));
    if (bounded.stopped() || control.stopped.get()) {
      return stoppedStep(control, running);
    }
    return toolResultStep(control, node, running, bounded.value(), started);
  }

  private RunContext toolRunContext(WorkflowRun run, RunControl control, ToolGrant grant) {
    RunContext workflowContext =
        new RunContext(
            run.workflowRunId(),
            null,
            "wf:" + run.workflowRunId(),
            "workflow",
            RunMode.NORMAL,
            deadlineOf(run),
            control.token,
            null);
    workflowContext.toolGrant(grant);
    Principal principal = PrincipalContext.currentOrNull();
    if (principal != null && principal.id() != null) {
      workflowContext.ownerPrincipalId(principal.id());
    }
    return workflowContext;
  }

  private ToolResult invokeTool(
      RunContext workflowContext,
      WorkflowNodeExecution running,
      WorkflowNodeSpec node,
      String substituted,
      ToolGrant grant) {
    Profile previous = ProfileContext.replace(null);
    try (RunContext.Scope ignored = RunContext.open(workflowContext)) {
      return toolExecutor.execute(
          "wf:" + workflowContext.runId(),
          new ToolCallRequest(running.executionId(), node.toolName(), substituted),
          grant);
    } finally {
      ProfileContext.restore(previous);
    }
  }

  private Step toolResultStep(
      RunControl control,
      WorkflowNodeSpec node,
      WorkflowNodeExecution running,
      ToolResult result,
      Instant started) {
    if (result.success()) {
      return complete(
          control,
          running,
          WorkflowNodeStatus.SUCCEEDED,
          writeJson(parseOrWrap(result.content())),
          null,
          0,
          0,
          0,
          started);
    }
    if (node.captureFailureAsOutput()) {
      JsonNode captured = jsonAfterNewline(result.errorMessage());
      if (captured != null) {
        return complete(
            control,
            running,
            WorkflowNodeStatus.SUCCEEDED,
            writeJson(captured),
            null,
            0,
            0,
            0,
            started);
      }
    }
    return complete(
        control, running, WorkflowNodeStatus.FAILED, null, result.errorMessage(), 0, 0, 0, started);
  }

  private Step runAgent(
      WorkflowRun run,
      WorkflowNodeSpec node,
      Map<String, JsonNode> outputs,
      RunControl control,
      WorkflowNodeExecution running,
      Instant started) {
    if (agents == null) {
      return complete(
          control, running, WorkflowNodeStatus.FAILED, null, "未装配 Agent 调用器", 0, 0, 0, started);
    }
    if (control.token.isCancelled()) {
      return stoppedStep(control, running);
    }
    JsonNode vars = readTree(WorkflowVars.userVars(run.varsJson()));
    String template = node.promptTemplate() == null ? "" : node.promptTemplate();
    JsonNode rendered = substitutor.apply(TextNode.valueOf(template), outputs, vars);
    String prompt = rendered.isTextual() ? rendered.asText() : writeJson(rendered);
    AtomicReference<String> child = new AtomicReference<>();
    WorkflowAgentCall call = agentCall(run, node, prompt, control, running, child);
    Bounded<WorkflowAgentOutcome> bounded =
        callWithBounds(run, control, "wf-agent-" + run.workflowRunId(), () -> agents.invoke(call));
    if (bounded.stopped() || control.stopped.get()) {
      return stoppedStep(control, running);
    }
    return agentOutcomeStep(control, node, running, child, bounded.value(), started);
  }

  private WorkflowAgentCall agentCall(
      WorkflowRun run,
      WorkflowNodeSpec node,
      String prompt,
      RunControl control,
      WorkflowNodeExecution running,
      AtomicReference<String> child) {
    return new WorkflowAgentCall(
        run.workflowRunId(),
        node.id(),
        node.agentName(),
        node.outputSchema(),
        prompt,
        run.traceId(),
        run.projectId(),
        run.env(),
        control.token::isCancelled,
        id -> rememberChild(control, running, child, id));
  }

  private Step agentOutcomeStep(
      RunControl control,
      WorkflowNodeSpec node,
      WorkflowNodeExecution running,
      AtomicReference<String> child,
      WorkflowAgentOutcome outcome,
      Instant started) {
    if (outcome.childRunId() != null) {
      rememberChild(control, running, child, outcome.childRunId());
    }
    if (control.token.isCancelled()) {
      return stoppedStep(control, running);
    }
    WorkflowNodeExecution bound = withChild(running, child.get());
    if (outcome.cancelled()) {
      return complete(
          control,
          bound,
          WorkflowNodeStatus.CANCELLED,
          null,
          "cancelled",
          outcome.promptTokens(),
          outcome.completionTokens(),
          outcome.cacheReadTokens(),
          started);
    }
    if (!outcome.success()) {
      return complete(
          control,
          bound,
          WorkflowNodeStatus.FAILED,
          null,
          outcome.errorMessage(),
          outcome.promptTokens(),
          outcome.completionTokens(),
          outcome.cacheReadTokens(),
          started);
    }
    StructuredOutputValidationResult checked =
        validateOutput(node.outputSchema(), outcome.outputJson());
    if (!checked.valid()) {
      return complete(
          control,
          bound,
          WorkflowNodeStatus.FAILED,
          null,
          String.join("; ", checked.errors()),
          outcome.promptTokens(),
          outcome.completionTokens(),
          outcome.cacheReadTokens(),
          started);
    }
    return complete(
        control,
        bound,
        WorkflowNodeStatus.SUCCEEDED,
        writeJson(checked.parsedJson()),
        null,
        outcome.promptTokens(),
        outcome.completionTokens(),
        outcome.cacheReadTokens(),
        started);
  }

  private Step runParallel(
      WorkflowRun run,
      WorkflowDefinition definition,
      WorkflowNodeSpec node,
      Map<String, JsonNode> outputs,
      RunControl control,
      WorkflowNodeExecution running,
      Instant started) {
    List<Step> steps;
    try {
      steps = executeBranches(run, definition, node, outputs, control);
    } catch (RuntimeException failure) {
      if (control.stopped.get() || control.token.isCancelled()) {
        return stoppedStep(control, running);
      }
      LOG.debug("parallel branch failed: {}", safe(failure.getMessage()));
      return complete(
          control,
          running,
          WorkflowNodeStatus.FAILED,
          null,
          safe(failure.getMessage()),
          0,
          0,
          0,
          started);
    }
    if (control.stopped.get() || control.token.isCancelled()) {
      return stoppedStep(control, running);
    }
    return completeParallel(control, node, running, steps, started);
  }

  @SuppressWarnings("PMD.ThreadPoolCreationRule")
  private List<Step> executeBranches(
      WorkflowRun run,
      WorkflowDefinition definition,
      WorkflowNodeSpec node,
      Map<String, JsonNode> outputs,
      RunControl control) {
    int permits = node.maxParallelBranches();
    if (permits < 1) {
      permits = node.branches().size();
    }
    if (permits < 1) {
      permits = 1;
    }
    Semaphore semaphore = new Semaphore(permits);
    RuntimeContextSnapshot snapshot = RuntimeContextSnapshot.capture();
    ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
    List<Future<Step>> futures = new ArrayList<>();
    try {
      for (String branchId : node.branches()) {
        WorkflowNodeSpec branch = definition.node(branchId);
        futures.add(
            pool.submit(
                snapshot.wrapCallable(
                    () -> runBranch(run, definition, branch, outputs, control, semaphore))));
      }
      List<Step> steps = new ArrayList<>();
      for (Future<Step> future : futures) {
        steps.add(awaitBranch(run, control, future));
        if (control.stopped.get()) {
          cancelFutures(futures);
          return List.of();
        }
      }
      return steps;
    } catch (RuntimeException failure) {
      cancelFutures(futures);
      throw failure;
    } finally {
      pool.shutdownNow();
    }
  }

  private Step runBranch(
      WorkflowRun run,
      WorkflowDefinition definition,
      WorkflowNodeSpec branch,
      Map<String, JsonNode> outputs,
      RunControl control,
      Semaphore semaphore) {
    control.attach(Thread.currentThread());
    try {
      if (control.token.isCancelled()) {
        return cancelledBranch(run, branch, control);
      }
      try {
        semaphore.acquire();
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        return cancelledBranch(run, branch, control);
      }
      try {
        if (control.token.isCancelled()) {
          return cancelledBranch(run, branch, control);
        }
        return execute(run, definition, branch, outputs, control);
      } finally {
        semaphore.release();
      }
    } finally {
      control.detach(Thread.currentThread());
    }
  }

  private Step completeParallel(
      RunControl control,
      WorkflowNodeSpec node,
      WorkflowNodeExecution running,
      List<Step> steps,
      Instant started) {
    ObjectNode combined = mapper.createObjectNode();
    int prompt = 0;
    int completion = 0;
    int cache = 0;
    WorkflowNodeStatus status = WorkflowNodeStatus.SUCCEEDED;
    for (int index = 0; index < steps.size(); index++) {
      Step step = steps.get(index);
      combined.set(node.branches().get(index), readTree(step.outputJson()));
      prompt = prompt + step.prompt();
      completion = completion + step.completion();
      cache = cache + step.cache();
      if (status == WorkflowNodeStatus.SUCCEEDED && step.status() != WorkflowNodeStatus.SUCCEEDED) {
        status = step.status();
      }
    }
    String error = status == WorkflowNodeStatus.SUCCEEDED ? null : status.name();
    return complete(
        control, running, status, writeJson(combined), error, prompt, completion, cache, started);
  }

  private Step awaitBranch(WorkflowRun run, RunControl control, Future<Step> future) {
    while (true) {
      if (control.stopped.get() || control.token.isCancelled()) {
        future.cancel(true);
        return stoppedStep(control, null);
      }
      if (timedOut(run)) {
        stopForTimeout(run.workflowRunId(), control);
        future.cancel(true);
        return stoppedStep(control, null);
      }
      long remaining = remainingMillis(run);
      long wait = remaining <= 0L ? 1L : Math.min(POLL_MS, remaining);
      try {
        return future.get(wait, TimeUnit.MILLISECONDS);
      } catch (TimeoutException ignored) {
        // 继续轮询取消与硬截止。
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        future.cancel(true);
        return stoppedStep(control, null);
      } catch (CancellationException cancelled) {
        return stoppedStep(control, null);
      } catch (ExecutionException failure) {
        Throwable cause = failure.getCause();
        if (cause instanceof RuntimeException runtime) {
          throw runtime;
        }
        if (cause instanceof Error error) {
          throw error;
        }
        throw new IllegalStateException("parallel branch failed", cause);
      }
    }
  }

  private static void cancelFutures(List<Future<Step>> futures) {
    for (Future<Step> future : futures) {
      future.cancel(true);
    }
  }

  private boolean timedOut(WorkflowRun run) {
    Integer seconds = run.maxTimeoutSeconds();
    if (seconds == null || seconds < 1) {
      return false;
    }
    Instant deadline = run.startedAt().plusSeconds(seconds);
    return clock.instant().isAfter(deadline);
  }

  private long remainingMillis(WorkflowRun run) {
    Integer seconds = run.maxTimeoutSeconds();
    if (seconds == null || seconds < 1) {
      return Long.MAX_VALUE;
    }
    return java.time.Duration.between(clock.instant(), run.startedAt().plusSeconds(seconds))
        .toMillis();
  }

  private Instant deadlineOf(WorkflowRun run) {
    Integer seconds = run.maxTimeoutSeconds();
    if (seconds == null || seconds < 1) {
      return null;
    }
    return run.startedAt().plusSeconds(seconds);
  }

  private <T> Bounded<T> callWithBounds(
      WorkflowRun run, RunControl control, String name, java.util.concurrent.Callable<T> body) {
    RuntimeContextSnapshot snapshot = RuntimeContextSnapshot.capture();
    FutureTask<T> task = new FutureTask<>(snapshot.wrapCallable(body));
    Thread worker = Thread.ofVirtual().name(name).start(task);
    control.attach(worker);
    try {
      while (true) {
        if (control.stopped.get() || control.token.isCancelled()) {
          task.cancel(true);
          worker.interrupt();
          return Bounded.stoppedResult();
        }
        if (timedOut(run)) {
          stopForTimeout(run.workflowRunId(), control);
          task.cancel(true);
          worker.interrupt();
          return Bounded.stoppedResult();
        }
        long remaining = remainingMillis(run);
        long wait = remaining <= 0L ? 1L : Math.min(POLL_MS, remaining);
        try {
          return Bounded.done(task.get(wait, TimeUnit.MILLISECONDS));
        } catch (TimeoutException ignored) {
          // 继续轮询取消与硬截止。
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          task.cancel(true);
          worker.interrupt();
          return Bounded.stoppedResult();
        } catch (CancellationException cancelled) {
          return Bounded.stoppedResult();
        } catch (ExecutionException failure) {
          Throwable cause = failure.getCause();
          if (cause instanceof RuntimeException runtime) {
            throw runtime;
          }
          if (cause instanceof Error error) {
            throw error;
          }
          throw new IllegalStateException("workflow node failed", cause);
        }
      }
    } finally {
      control.detach(worker);
    }
  }

  private Step stoppedStep(RunControl control, WorkflowNodeExecution running) {
    return new Step(WorkflowNodeStatus.CANCELLED, null, cancelledReason(control), 0, 0, 0);
  }

  private static String cancelledReason(RunControl control) {
    return control.token.cause() == CancellationToken.Cause.TIMED_OUT ? "timed out" : "cancelled";
  }

  private Step cancelledBranch(WorkflowRun run, WorkflowNodeSpec branch, RunControl control) {
    Instant started = clock.instant();
    WorkflowNodeExecution row =
        execution(
            ident("wfx"),
            run,
            branch,
            attemptOf(run.workflowRunId(), branch.id()),
            WorkflowNodeStatus.CANCELLED,
            null,
            null,
            null,
            cancelledReason(control),
            0,
            0,
            0,
            started,
            clock.instant());
    saveNode(control, row);
    return new Step(WorkflowNodeStatus.CANCELLED, null, cancelledReason(control), 0, 0, 0);
  }

  private record Bounded<T>(T value, boolean stopped) {
    private static <T> Bounded<T> done(T value) {
      return new Bounded<>(value, false);
    }

    private static <T> Bounded<T> stoppedResult() {
      return new Bounded<>(null, true);
    }
  }

  private Route route(
      WorkflowDefinition definition,
      WorkflowNodeSpec node,
      JsonNode output,
      Map<String, Integer> retries,
      RunControl control,
      boolean countAttempts) {
    JsonNode value = output == null ? mapper.createObjectNode() : output;
    if (node.type() == WorkflowNodeType.CONDITION_GATE_NODE) {
      String target = evaluator.select(node, value);
      RetryLoopEdgeSpec edge = retryBetween(definition, node.id(), target);
      if (edge != null) {
        return consume(edge, retries, control, countAttempts);
      }
      return Route.go(target);
    }
    for (RetryLoopEdgeSpec edge : definition.retryEdges()) {
      if (!node.id().equals(edge.from())) {
        continue;
      }
      if (evaluator.evaluate(edge.condition(), value)) {
        return consume(edge, retries, control, countAttempts);
      }
    }
    for (WorkflowEdgeSpec edge : definition.edges()) {
      if (node.id().equals(edge.from())) {
        return Route.go(edge.to());
      }
    }
    return Route.done();
  }

  private Route consume(
      RetryLoopEdgeSpec edge,
      Map<String, Integer> retries,
      RunControl control,
      boolean countAttempts) {
    if (!countAttempts) {
      return Route.go(edge.to());
    }
    String key = edge.from() + "->" + edge.to();
    int count = retries.getOrDefault(key, 0) + 1;
    retries.put(key, count);
    if (edge.rollbackWorkspaceOnExhaust()) {
      control.healArmed.set(true);
    }
    if (count > edge.maxAttempts()) {
      return Route.exhaust(edge.rollbackWorkspaceOnExhaust());
    }
    return Route.go(edge.to());
  }

  private String advance(
      WorkflowDefinition definition,
      String cursor,
      Set<String> skip,
      Map<String, JsonNode> outputs) {
    Set<String> seen = new HashSet<>(definition.nodes().size() + 1);
    Map<String, Integer> ignored = new HashMap<>(definition.retryEdges().size() + 1);
    RunControl inert = new RunControl();
    while (cursor != null && skip.contains(cursor)) {
      if (!seen.add(cursor)) {
        return null;
      }
      WorkflowNodeSpec node = definition.node(cursor);
      if (node == null) {
        return null;
      }
      Route route = route(definition, node, outputs.get(cursor), ignored, inert, false);
      cursor = route.next();
    }
    return cursor;
  }

  private void rollbackHeal(RunControl control) {
    if (rollback == null) {
      return;
    }
    List<String> ids;
    control.lock.lock();
    try {
      ids = List.copyOf(control.healIds);
    } finally {
      control.lock.unlock();
    }
    Principal principal = PrincipalContext.currentOrNull();
    if (principal == null) {
      principal = Principal.ANONYMOUS;
    }
    for (int index = ids.size() - 1; index >= 0; index--) {
      String child = ids.get(index);
      try {
        rollback.rollback(child, List.of(), principal);
      } catch (RuntimeException failure) {
        LOG.debug("workflow rollback failed: {}", safe(failure.getMessage()));
      }
    }
  }

  private void rememberChild(
      RunControl control, WorkflowNodeExecution running, AtomicReference<String> child, String id) {
    if (id == null || id.isBlank()) {
      return;
    }
    control.lock.lock();
    try {
      if (!control.active.contains(id)) {
        control.active.add(id);
      }
      if (control.healArmed.get() && !control.healIds.contains(id)) {
        control.healIds.add(id);
      }
    } finally {
      control.lock.unlock();
    }
    child.set(id);
    if (control.stopped.get()) {
      cancelChild(id);
    }
    saveNode(control, withChild(running, id));
  }

  private void finish(WorkflowRun run, WorkflowStatus status, String reason, String output) {
    RunControl control = control(run.workflowRunId());
    if (control.stopped.get()) {
      return;
    }
    WorkflowRun done;
    control.stateLock.lock();
    try {
      if (control.stopped.get()) {
        return;
      }
      WorkflowRun current = store.findRun(run.workflowRunId()).orElse(run);
      if (current.status().terminal()) {
        return;
      }
      done = terminal(current, status, reason, output);
      store.saveRun(done);
    } finally {
      control.stateLock.unlock();
    }
    enqueue(done);
  }

  private WorkflowRun terminal(
      WorkflowRun run, WorkflowStatus status, String reason, String output) {
    return new WorkflowRun(
        run.workflowRunId(),
        run.workflowName(),
        run.workflowVersion(),
        run.projectId(),
        run.env(),
        run.traceId(),
        status,
        clip(reason),
        run.varsJson(),
        output,
        run.callbackUrl(),
        run.maxTotalTokens(),
        run.maxTimeoutSeconds(),
        run.promptTokens(),
        run.completionTokens(),
        run.cacheReadTokens(),
        run.resumeCount(),
        run.startedAt(),
        clock.instant());
  }

  private void persistRun(RunControl control, WorkflowRun run) {
    control.stateLock.lock();
    try {
      if (control.stopped.get()) {
        return;
      }
      WorkflowRun current = store.findRun(run.workflowRunId()).orElse(null);
      if (current != null && current.status().terminal()) {
        return;
      }
      store.saveRun(run);
    } finally {
      control.stateLock.unlock();
    }
  }

  private void saveNode(RunControl control, WorkflowNodeExecution execution) {
    control.stateLock.lock();
    try {
      if (control.stopped.get()) {
        return;
      }
      store.saveNodeExecution(execution);
    } finally {
      control.stateLock.unlock();
    }
  }

  private void stopForCancel(String runId, RunControl control) {
    control.cancelled.set(true);
    boolean first = !control.stopped.getAndSet(true);
    if (first) {
      control.token.cancel(CancellationToken.Cause.USER_CANCELLED);
    }
    control.interruptWorkers();
    control.cancelAsync();
    cancelActiveChildren(control);
    terminateRun(
        runId,
        WorkflowStatus.CANCELLED,
        "cancelled",
        null,
        control,
        WorkflowNodeStatus.CANCELLED,
        "cancelled",
        true);
  }

  private void stopForTimeout(String runId, RunControl control) {
    boolean first = !control.stopped.getAndSet(true);
    if (first) {
      control.token.cancel(CancellationToken.Cause.TIMED_OUT);
    }
    control.interruptWorkers();
    control.cancelAsync();
    cancelActiveChildren(control);
    terminateRun(
        runId,
        WorkflowStatus.TIMED_OUT,
        "timed out",
        null,
        control,
        WorkflowNodeStatus.FAILED,
        "timed out",
        true);
  }

  private void cancelActiveChildren(RunControl control) {
    List<String> children;
    control.lock.lock();
    try {
      children = List.copyOf(control.active);
    } finally {
      control.lock.unlock();
    }
    for (String child : children) {
      cancelChild(child);
    }
  }

  private WorkflowRun terminateRun(
      String runId,
      WorkflowStatus status,
      String reason,
      String output,
      RunControl control,
      WorkflowNodeStatus nodeStatus,
      String nodeError,
      boolean skipRest) {
    WorkflowRun done = null;
    control.stateLock.lock();
    try {
      markRunningNodes(runId, nodeStatus, nodeError);
      WorkflowRun current = store.findRun(runId).orElse(null);
      if (current != null && !current.status().terminal()) {
        done = terminal(current, status, reason, output == null ? current.outputJson() : output);
        store.saveRun(done);
      }
    } finally {
      control.stateLock.unlock();
    }
    if (done != null) {
      enqueue(done);
      if (skipRest) {
        try {
          skipRemaining(loadDefinition(done), runId);
        } catch (RuntimeException failure) {
          LOG.debug("workflow skip remaining failed: {}", safe(failure.getMessage()));
        }
      }
    }
    return done;
  }

  private void markRunningNodes(String runId, WorkflowNodeStatus status, String error) {
    Instant now = clock.instant();
    for (WorkflowNodeExecution execution : store.listNodeExecutions(runId)) {
      if (execution.status() != WorkflowNodeStatus.RUNNING) {
        continue;
      }
      long duration =
          Math.max(
              0L,
              execution.startedAt() == null
                  ? 0L
                  : java.time.Duration.between(execution.startedAt(), now).toMillis());
      store.saveNodeExecution(
          new WorkflowNodeExecution(
              execution.executionId(),
              execution.workflowRunId(),
              execution.nodeId(),
              execution.nodeType(),
              execution.attempt(),
              status,
              execution.childRunId(),
              execution.inputJson(),
              execution.outputJson(),
              error,
              execution.promptTokens(),
              execution.completionTokens(),
              execution.cacheReadTokens(),
              duration,
              execution.startedAt(),
              now));
    }
  }

  private void enqueue(WorkflowRun run) {
    if (webhooks == null || run.callbackUrl() == null) {
      return;
    }
    try {
      Instant now = clock.instant();
      ObjectNode payload = mapper.createObjectNode();
      payload.put("workflowRunId", run.workflowRunId());
      payload.put("status", run.status().name());
      payload.set("output", readTree(run.outputJson()));
      webhooks.enqueue(
          new WebhookDelivery(
              ident("whd"),
              run.workflowRunId() + ":r" + run.resumeCount(),
              run.projectId(),
              run.env(),
              run.callbackUrl(),
              Map.of(),
              writeJson(payload),
              WebhookDeliveryStatus.PENDING,
              0,
              MAX_WEBHOOK_ATTEMPTS,
              now,
              null,
              null,
              now,
              now));
    } catch (RuntimeException failure) {
      LOG.debug("workflow webhook enqueue failed: {}", safe(failure.getMessage()));
    }
  }

  private void skipRemaining(WorkflowDefinition definition, String runId) {
    Set<String> have = new HashSet<>(definition.nodes().size() + 1);
    for (WorkflowNodeExecution execution : store.listNodeExecutions(runId)) {
      have.add(execution.nodeId());
    }
    WorkflowRun run = requireRun(runId);
    Instant now = clock.instant();
    for (WorkflowNodeSpec node : definition.nodes()) {
      if (have.contains(node.id())) {
        continue;
      }
      store.saveNodeExecution(
          execution(
              ident("wfx"),
              run,
              node,
              1,
              WorkflowNodeStatus.SKIPPED,
              null,
              null,
              null,
              null,
              0,
              0,
              0,
              now,
              now));
    }
  }

  private Set<String> succeededNodes(String runId, Map<String, JsonNode> outputs) {
    Map<String, WorkflowNodeExecution> latest = new HashMap<>(16);
    for (WorkflowNodeExecution execution : store.listNodeExecutions(runId)) {
      latest.put(execution.nodeId(), execution);
    }
    Set<String> skip = new HashSet<>(latest.size() + 1);
    for (WorkflowNodeExecution execution : latest.values()) {
      if (execution.status() != WorkflowNodeStatus.SUCCEEDED) {
        continue;
      }
      skip.add(execution.nodeId());
      outputs.put(execution.nodeId(), readTree(execution.outputJson()));
    }
    return skip;
  }

  private StructuredOutputValidationResult validateOutput(String schemaName, String output) {
    try {
      OutputSchemaSpec spec = schemas.resolve(schemaName);
      return StructuredOutputValidator.shared().validate(spec, output);
    } catch (RuntimeException failure) {
      return StructuredOutputValidationResult.fail(List.of(safe(failure.getMessage())), false);
    }
  }

  private JsonNode incoming(
      WorkflowDefinition definition, WorkflowNodeSpec gate, Map<String, JsonNode> outputs) {
    for (WorkflowEdgeSpec edge : definition.edges()) {
      if (gate.id().equals(edge.to()) && outputs.containsKey(edge.from())) {
        return outputs.get(edge.from());
      }
    }
    if (!outputs.isEmpty()) {
      return outputs.values().iterator().next();
    }
    return mapper.createObjectNode();
  }

  private Step complete(
      RunControl control,
      WorkflowNodeExecution running,
      WorkflowNodeStatus status,
      String output,
      String error,
      int prompt,
      int completion,
      int cache,
      Instant started) {
    Instant finished = clock.instant();
    long duration = Math.max(0L, java.time.Duration.between(started, finished).toMillis());
    control.stateLock.lock();
    try {
      if (control.stopped.get()) {
        return new Step(
            WorkflowNodeStatus.CANCELLED,
            null,
            cancelledReason(control),
            prompt,
            completion,
            cache);
      }
      store.saveNodeExecution(
          execution(
              running.executionId(),
              running.workflowRunId(),
              running.nodeId(),
              running.nodeType(),
              running.attempt(),
              status,
              running.childRunId(),
              output,
              error,
              prompt,
              completion,
              cache,
              duration,
              started,
              finished));
      return new Step(status, output, error, prompt, completion, cache);
    } finally {
      control.stateLock.unlock();
    }
  }

  private WorkflowRun addTokens(WorkflowRun run, Step step) {
    return new WorkflowRun(
        run.workflowRunId(),
        run.workflowName(),
        run.workflowVersion(),
        run.projectId(),
        run.env(),
        run.traceId(),
        run.status(),
        run.stopReason(),
        run.varsJson(),
        run.outputJson(),
        run.callbackUrl(),
        run.maxTotalTokens(),
        run.maxTimeoutSeconds(),
        run.promptTokens() + step.prompt(),
        run.completionTokens() + step.completion(),
        run.cacheReadTokens() + step.cache(),
        run.resumeCount(),
        run.startedAt(),
        run.finishedAt());
  }

  private WorkflowRun withOutput(WorkflowRun run, String output) {
    return new WorkflowRun(
        run.workflowRunId(),
        run.workflowName(),
        run.workflowVersion(),
        run.projectId(),
        run.env(),
        run.traceId(),
        run.status(),
        run.stopReason(),
        run.varsJson(),
        output,
        run.callbackUrl(),
        run.maxTotalTokens(),
        run.maxTimeoutSeconds(),
        run.promptTokens(),
        run.completionTokens(),
        run.cacheReadTokens(),
        run.resumeCount(),
        run.startedAt(),
        run.finishedAt());
  }

  private WorkflowNodeExecution withChild(WorkflowNodeExecution running, String child) {
    return execution(
        running.executionId(),
        running.workflowRunId(),
        running.nodeId(),
        running.nodeType(),
        running.attempt(),
        running.status(),
        child,
        running.inputJson(),
        running.errorMessage(),
        running.promptTokens(),
        running.completionTokens(),
        running.cacheReadTokens(),
        running.durationMs(),
        running.startedAt(),
        running.finishedAt());
  }

  private WorkflowNodeExecution execution(
      String executionId,
      WorkflowRun run,
      WorkflowNodeSpec node,
      int attempt,
      WorkflowNodeStatus status,
      String child,
      String input,
      String output,
      String error,
      int prompt,
      int completion,
      int cache,
      Instant started,
      Instant finished) {
    return execution(
        executionId,
        run.workflowRunId(),
        node.id(),
        node.type(),
        attempt,
        status,
        child,
        output == null ? input : output,
        error,
        prompt,
        completion,
        cache,
        0L,
        started,
        finished);
  }

  private WorkflowNodeExecution execution(
      String executionId,
      String runId,
      String nodeId,
      WorkflowNodeType type,
      int attempt,
      WorkflowNodeStatus status,
      String child,
      String output,
      String error,
      int prompt,
      int completion,
      int cache,
      long duration,
      Instant started,
      Instant finished) {
    return new WorkflowNodeExecution(
        executionId,
        runId,
        nodeId,
        type,
        attempt,
        status,
        child,
        null,
        output,
        error,
        prompt,
        completion,
        cache,
        duration,
        started,
        finished);
  }

  private int attemptOf(String runId, String nodeId) {
    int count = 1;
    for (WorkflowNodeExecution execution : store.listNodeExecutions(runId)) {
      if (nodeId.equals(execution.nodeId())) {
        count++;
      }
    }
    return count;
  }

  private boolean overBudget(WorkflowRun run) {
    Integer cap = run.maxTotalTokens();
    if (cap == null) {
      return false;
    }
    return run.totalTokens() >= cap;
  }

  private WorkflowDefinition loadDefinition(WorkflowRun run) {
    return store
        .findDefinition(run.projectId(), run.workflowName())
        .map(documents::hydrate)
        .orElseThrow(() -> new WorkflowNotFoundException("工作流不存在: " + run.workflowName()));
  }

  private WorkflowRun requireRun(String workflowRunId) {
    return store
        .findRun(workflowRunId)
        .orElseThrow(() -> new WorkflowNotFoundException("工作流运行不存在: " + workflowRunId));
  }

  private WorkflowRunDetail detail(String workflowRunId) {
    return new WorkflowRunDetail(
        requireRun(workflowRunId), store.listNodeExecutions(workflowRunId));
  }

  private RunControl control(String runId) {
    return controls.computeIfAbsent(runId, RunControl::new);
  }

  private RunControl freshControl(String runId) {
    RunControl control = new RunControl(runId);
    controls.put(runId, control);
    return control;
  }

  private void cancelChild(String child) {
    if (canceller == null) {
      return;
    }
    try {
      canceller.cancel(child);
    } catch (RuntimeException failure) {
      LOG.debug("cancel child failed: {}", safe(failure.getMessage()));
    }
  }

  private JsonNode parseOrWrap(String content) {
    JsonNode parsed = tryParse(content);
    if (parsed != null && parsed.isObject()) {
      return parsed;
    }
    if (parsed != null && parsed.isArray()) {
      return parsed;
    }
    ObjectNode wrapped = mapper.createObjectNode();
    wrapped.put("content", content == null ? "" : content);
    return wrapped;
  }

  private JsonNode jsonAfterNewline(String message) {
    if (message == null) {
      return null;
    }
    int split = message.indexOf('\n');
    if (split < 0) {
      return null;
    }
    JsonNode parsed = tryParse(message.substring(split + 1).trim());
    if (parsed != null && parsed.isObject()) {
      return parsed;
    }
    return null;
  }

  private JsonNode readTree(String json) {
    JsonNode parsed = tryParse(json);
    if (parsed == null) {
      return mapper.createObjectNode();
    }
    return parsed;
  }

  private JsonNode tryParse(String json) {
    if (json == null || json.isBlank()) {
      return null;
    }
    try {
      return mapper.readTree(json);
    } catch (RuntimeException failure) {
      return null;
    } catch (java.io.IOException failure) {
      return null;
    }
  }

  private String writeJson(JsonNode node) {
    try {
      return mapper.writeValueAsString(node == null ? mapper.createObjectNode() : node);
    } catch (java.io.IOException failure) {
      return "{}";
    }
  }

  private static RetryLoopEdgeSpec retryBetween(
      WorkflowDefinition definition, String from, String to) {
    for (RetryLoopEdgeSpec edge : definition.retryEdges()) {
      if (from.equals(edge.from()) && to.equals(edge.to())) {
        return edge;
      }
    }
    return null;
  }

  private static WorkflowStatus statusOf(WorkflowNodeStatus status) {
    if (status == WorkflowNodeStatus.CANCELLED) {
      return WorkflowStatus.CANCELLED;
    }
    return WorkflowStatus.FAILED;
  }

  private static Integer budgetTokens(WorkflowStartRequest request, WorkflowDefinition definition) {
    if (request.maxTotalTokens() != null) {
      return request.maxTotalTokens();
    }
    return definition.budget().maxTotalTokens();
  }

  private static Integer budgetTimeout(
      WorkflowStartRequest request, WorkflowDefinition definition) {
    if (request.maxTimeoutSeconds() != null) {
      return request.maxTimeoutSeconds();
    }
    return definition.budget().maxTimeoutSeconds();
  }

  private static String traceOf(WorkflowStartRequest request) {
    if (request.traceId() != null && !request.traceId().isBlank()) {
      return request.traceId();
    }
    String current = TraceContext.traceId();
    if (current != null && !current.isBlank()) {
      return current;
    }
    return ident("trc");
  }

  private static String blankProject(String projectId) {
    if (projectId == null || projectId.isBlank()) {
      return ProjectContext.DEFAULT_PROJECT_ID;
    }
    return projectId;
  }

  private static String blankToNull(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    return value;
  }

  private static String clip(String reason) {
    if (reason == null) {
      return null;
    }
    int limit = 64;
    if (reason.length() <= limit) {
      return reason;
    }
    return reason.substring(0, limit);
  }

  private static String ident(String prefix) {
    return prefix + UUID.randomUUID().toString().replace("-", "");
  }

  private static String safe(String value) {
    if (value == null) {
      return "";
    }
    return value.replaceAll("[\r\n]", "_");
  }

  @SuppressWarnings("PMD.ThreadPoolCreationRule")
  private static ExecutorService newVirtualPool() {
    return Executors.newVirtualThreadPerTaskExecutor();
  }

  private static final class RunControl {
    private final String runId;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final AtomicBoolean stopped = new AtomicBoolean();
    private final AtomicBoolean healArmed = new AtomicBoolean();
    private final CancellationToken token = new CancellationToken();
    private final ReentrantLock lock = new ReentrantLock();
    private final ReentrantLock stateLock = new ReentrantLock();
    private final List<String> active = new ArrayList<>();
    private final List<String> healIds = new ArrayList<>();
    private final Set<Thread> workers = ConcurrentHashMap.newKeySet();
    private volatile Future<?> asyncTask;

    private RunControl() {
      this("");
    }

    private RunControl(String runId) {
      this.runId = runId;
    }

    private void attach(Thread thread) {
      if (thread != null) {
        workers.add(thread);
      }
    }

    private void detach(Thread thread) {
      if (thread != null) {
        workers.remove(thread);
      }
    }

    private void interruptWorkers() {
      Thread self = Thread.currentThread();
      for (Thread worker : workers) {
        if (worker != self) {
          worker.interrupt();
        }
      }
    }

    private void cancelAsync() {
      Future<?> task = asyncTask;
      if (task != null) {
        boolean cancelled = task.cancel(true);
        if (cancelled) {
          LOG.debug("workflow async task cancelled");
        }
      }
    }
  }

  private record Route(String next, boolean exhausted, boolean rollback) {
    private static Route go(String next) {
      return new Route(next, false, false);
    }

    private static Route done() {
      return new Route(null, false, false);
    }

    private static Route exhaust(boolean rollback) {
      return new Route(null, true, rollback);
    }
  }

  private record Step(
      WorkflowNodeStatus status,
      String outputJson,
      String error,
      int prompt,
      int completion,
      int cache) {}
}
