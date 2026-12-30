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
import com.qualityos.core.run.RuntimeContextSnapshot;
import com.qualityos.core.schema.OutputSchemaSpec;
import com.qualityos.core.schema.QaSchemaCatalog;
import com.qualityos.core.schema.StructuredOutputValidationResult;
import com.qualityos.core.schema.StructuredOutputValidator;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.tool.ToolExecutor;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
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
    this.asyncPool = newVirtualPool();
  }

  @Override
  public void close() {
    for (RunControl control : controls.values()) {
      Future<?> task = control.asyncTask;
      if (task != null) {
        boolean cancelled = task.cancel(true);
        if (cancelled) {
          LOG.debug("workflow async task cancelled");
        }
      }
    }
    asyncPool.close();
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
    RunControl control = control(runId);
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
    control.cancelled.set(true);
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
    RunControl control = control(workflowRunId);
    control.lock.lock();
    try {
      control.cancelled.set(false);
      control.healArmed.set(false);
      control.healIds.clear();
      control.active.clear();
    } finally {
      control.lock.unlock();
    }
    int nextCount = run.resumeCount() + 1;
    store.saveRun(
        new WorkflowRun(
            run.workflowRunId(),
            run.workflowName(),
            run.workflowVersion(),
            run.projectId(),
            run.env(),
            run.traceId(),
            WorkflowStatus.RUNNING,
            null,
            WorkflowVars.withResumeCount(run.varsJson(), nextCount),
            run.outputJson(),
            run.callbackUrl(),
            run.maxTotalTokens(),
            run.maxTimeoutSeconds(),
            run.promptTokens(),
            run.completionTokens(),
            run.cacheReadTokens(),
            nextCount,
            run.startedAt(),
            null));
    drive(workflowRunId);
    return detail(workflowRunId);
  }

  /**
   * 驱动一次运行。
   *
   * <p>PRD-Q02：进入编排前按运行行自己的 {@code (projectId, env)} 打开 {@link ProjectContextHolder}——工具节点的沙箱校验、
   * 审计打标与 MCP 可见性都读当前作用域，只在运行行上记录而不打开，节点会按调用线程的默认 {@code default/local}
   * 求值（跨环境写规则、跨项目工具都可能被放行）。作用域从运行行读取而不是调用方线程，因此 `start` / `resume` / 异步池 三条入口（以及重启后由别的线程续跑）口径一致。
   */
  private void drive(String runId) {
    RunControl control = control(runId);
    try {
      WorkflowRun current = store.findRun(runId).orElse(null);
      try (ProjectContextHolder.Scope ignored =
          ProjectContextHolder.open(
              current == null
                  ? null
                  : ProjectContext.ofOrDefault(current.projectId(), current.env()))) {
        walk(runId, control);
      }
    } catch (RuntimeException failure) {
      LOG.debug("workflow drive failed: {}", safe(failure.getMessage()));
      WorkflowRun run = store.findRun(runId).orElse(null);
      if (run != null && !run.status().terminal()) {
        finish(run, WorkflowStatus.FAILED, "运行失败", run.outputJson());
      }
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
      if (control.cancelled.get()) {
        finish(run, WorkflowStatus.CANCELLED, "cancelled", lastOutput);
        skipRemaining(definition, runId);
        return;
      }
      if (timedOut(run)) {
        finish(run, WorkflowStatus.TIMED_OUT, "timed out", lastOutput);
        skipRemaining(definition, runId);
        return;
      }
      if (overBudget(run)) {
        finish(run, WorkflowStatus.BUDGET_EXCEEDED, "budget exceeded", lastOutput);
        skipRemaining(definition, runId);
        return;
      }
      ResumeCursor advanced = advance(definition, cursor, skip, outputs);
      if (advanced.looped()) {
        finish(requireRun(runId), WorkflowStatus.FAILED, "retry exhausted", lastOutput);
        skipRemaining(definition, runId);
        return;
      }
      cursor = advanced.nodeId();
      if (cursor == null) {
        finish(run, WorkflowStatus.SUCCEEDED, null, lastOutput);
        return;
      }
      WorkflowNodeSpec node = definition.node(cursor);
      Step step = execute(run, definition, node, outputs, control, skip);
      run = addTokens(requireRun(runId), step);
      if (step.outputJson() != null) {
        lastOutput = step.outputJson();
        outputs.put(node.id(), readTree(step.outputJson()));
      }
      run = withOutput(run, lastOutput);
      store.saveRun(run);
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
      RunControl control,
      Set<String> skip) {
    if (skip.contains(node.id())) {
      return succeededReplay(node.id(), outputs);
    }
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
    store.saveNodeExecution(running);
    try {
      if (control.cancelled.get()) {
        return complete(running, WorkflowNodeStatus.CANCELLED, null, "cancelled", 0, 0, 0, started);
      }
      if (node.type() == WorkflowNodeType.PARALLEL_BRANCH_NODE) {
        return runParallel(run, definition, node, outputs, control, running, started, skip);
      }
      if (node.type() == WorkflowNodeType.CONDITION_GATE_NODE) {
        JsonNode incoming = incoming(definition, node, outputs);
        String json = writeJson(incoming);
        return complete(running, WorkflowNodeStatus.SUCCEEDED, json, null, 0, 0, 0, started);
      }
      if (node.type() == WorkflowNodeType.DETERMINISTIC_TOOL_NODE) {
        return runTool(run, node, outputs, running, started);
      }
      return runAgent(run, node, outputs, control, running, started);
    } catch (RuntimeException failure) {
      LOG.debug("workflow node failed: {}", safe(failure.getMessage()));
      return complete(
          running, WorkflowNodeStatus.FAILED, null, safe(failure.getMessage()), 0, 0, 0, started);
    }
  }

  private Step runTool(
      WorkflowRun run,
      WorkflowNodeSpec node,
      Map<String, JsonNode> outputs,
      WorkflowNodeExecution running,
      Instant started) {
    if (toolExecutor == null) {
      return complete(running, WorkflowNodeStatus.FAILED, null, "未装配工具执行器", 0, 0, 0, started);
    }
    JsonNode vars = readTree(WorkflowVars.userVars(run.varsJson()));
    String args = node.toolArgsJson() == null ? "{}" : node.toolArgsJson();
    String substituted = substitutor.applyText(args, outputs, vars);
    Profile previous = ProfileContext.replace(null);
    ToolResult result;
    try {
      result =
          toolExecutor.execute(
              "wf:" + run.workflowRunId(),
              new ToolCallRequest(running.executionId(), node.toolName(), substituted));
    } finally {
      ProfileContext.restore(previous);
    }
    if (result.success()) {
      return complete(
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
            running, WorkflowNodeStatus.SUCCEEDED, writeJson(captured), null, 0, 0, 0, started);
      }
    }
    return complete(
        running, WorkflowNodeStatus.FAILED, null, result.errorMessage(), 0, 0, 0, started);
  }

  private Step runAgent(
      WorkflowRun run,
      WorkflowNodeSpec node,
      Map<String, JsonNode> outputs,
      RunControl control,
      WorkflowNodeExecution running,
      Instant started) {
    if (agents == null) {
      return complete(running, WorkflowNodeStatus.FAILED, null, "未装配 Agent 调用器", 0, 0, 0, started);
    }
    JsonNode vars = readTree(WorkflowVars.userVars(run.varsJson()));
    String template = node.promptTemplate() == null ? "" : node.promptTemplate();
    JsonNode rendered = substitutor.apply(TextNode.valueOf(template), outputs, vars);
    String prompt = rendered.isTextual() ? rendered.asText() : writeJson(rendered);
    AtomicReference<String> child = new AtomicReference<>();
    WorkflowAgentOutcome outcome =
        agents.invoke(
            new WorkflowAgentCall(
                run.workflowRunId(),
                node.id(),
                node.agentName(),
                node.outputSchema(),
                prompt,
                run.traceId(),
                run.projectId(),
                run.env(),
                control.cancelled::get,
                id -> rememberChild(control, running, child, id)));
    if (outcome.childRunId() != null) {
      rememberChild(control, running, child, outcome.childRunId());
    }
    if (outcome.cancelled() || control.cancelled.get()) {
      return complete(
          withChild(running, child.get()),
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
          withChild(running, child.get()),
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
          withChild(running, child.get()),
          WorkflowNodeStatus.FAILED,
          null,
          String.join("; ", checked.errors()),
          outcome.promptTokens(),
          outcome.completionTokens(),
          outcome.cacheReadTokens(),
          started);
    }
    return complete(
        withChild(running, child.get()),
        WorkflowNodeStatus.SUCCEEDED,
        writeJson(checked.parsedJson()),
        null,
        outcome.promptTokens(),
        outcome.completionTokens(),
        outcome.cacheReadTokens(),
        started);
  }

  @SuppressWarnings("PMD.ThreadPoolCreationRule")
  private Step runParallel(
      WorkflowRun run,
      WorkflowDefinition definition,
      WorkflowNodeSpec node,
      Map<String, JsonNode> outputs,
      RunControl control,
      WorkflowNodeExecution running,
      Instant started,
      Set<String> skip) {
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
    List<Step> steps = new ArrayList<>();
    try {
      List<Future<Step>> futures = new ArrayList<>();
      for (String branchId : node.branches()) {
        WorkflowNodeSpec branch = definition.node(branchId);
        futures.add(
            pool.submit(
                snapshot.wrapCallable(
                    () -> runBranch(run, definition, branch, outputs, control, skip, semaphore))));
      }
      for (Future<Step> future : futures) {
        steps.add(future.get());
      }
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      LOG.debug("parallel workflow interrupted");
      return complete(running, WorkflowNodeStatus.CANCELLED, null, "cancelled", 0, 0, 0, started);
    } catch (java.util.concurrent.ExecutionException failure) {
      LOG.debug("parallel branch failed: {}", safe(failure.getMessage()));
      return complete(
          running, WorkflowNodeStatus.FAILED, null, safe(failure.getMessage()), 0, 0, 0, started);
    } finally {
      pool.close();
    }
    ObjectNode combined = mapper.createObjectNode();
    int prompt = 0;
    int completion = 0;
    int cache = 0;
    WorkflowNodeStatus status = WorkflowNodeStatus.SUCCEEDED;
    if (control.cancelled.get()) {
      status = WorkflowNodeStatus.CANCELLED;
    }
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
        running, status, writeJson(combined), error, prompt, completion, cache, started);
  }

  private Step runBranch(
      WorkflowRun run,
      WorkflowDefinition definition,
      WorkflowNodeSpec branch,
      Map<String, JsonNode> outputs,
      RunControl control,
      Set<String> skip,
      Semaphore semaphore)
      throws InterruptedException {
    if (skip.contains(branch.id())) {
      return succeededReplay(branch.id(), outputs);
    }
    if (control.cancelled.get()) {
      return cancelledBranch(run, branch);
    }
    semaphore.acquire();
    try {
      if (control.cancelled.get()) {
        return cancelledBranch(run, branch);
      }
      return execute(run, definition, branch, outputs, control, skip);
    } finally {
      semaphore.release();
    }
  }

  private Step succeededReplay(String nodeId, Map<String, JsonNode> outputs) {
    return new Step(WorkflowNodeStatus.SUCCEEDED, writeJson(outputs.get(nodeId)), null, 0, 0, 0);
  }

  private Step cancelledBranch(WorkflowRun run, WorkflowNodeSpec branch) {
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
            "cancelled",
            0,
            0,
            0,
            started,
            clock.instant());
    store.saveNodeExecution(row);
    return new Step(WorkflowNodeStatus.CANCELLED, null, "cancelled", 0, 0, 0);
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

  private ResumeCursor advance(
      WorkflowDefinition definition,
      String cursor,
      Set<String> skip,
      Map<String, JsonNode> outputs) {
    Set<String> seen = new HashSet<>(definition.nodes().size() + 1);
    Map<String, Integer> ignored = new HashMap<>(definition.retryEdges().size() + 1);
    RunControl inert = new RunControl();
    while (cursor != null && skip.contains(cursor)) {
      if (!seen.add(cursor)) {
        return ResumeCursor.loop();
      }
      WorkflowNodeSpec node = definition.node(cursor);
      if (node == null) {
        return ResumeCursor.at(null);
      }
      Route route = route(definition, node, outputs.get(cursor), ignored, inert, false);
      cursor = route.next();
    }
    return ResumeCursor.at(cursor);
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
    store.saveNodeExecution(withChild(running, id));
  }

  private void finish(WorkflowRun run, WorkflowStatus status, String reason, String output) {
    if (run.status().terminal()) {
      return;
    }
    WorkflowRun done =
        new WorkflowRun(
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
    store.saveRun(done);
    enqueue(done);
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

  private boolean timedOut(WorkflowRun run) {
    Integer seconds = run.maxTimeoutSeconds();
    if (seconds == null || seconds < 1) {
      return false;
    }
    Instant deadline = run.startedAt().plusSeconds(seconds);
    return clock.instant().isAfter(deadline);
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
    return controls.computeIfAbsent(runId, key -> new RunControl());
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
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final AtomicBoolean healArmed = new AtomicBoolean();
    private final ReentrantLock lock = new ReentrantLock();
    private final List<String> active = new ArrayList<>();
    private final List<String> healIds = new ArrayList<>();
    private Future<?> asyncTask;
  }

  /** 续跑跳过已成功节点后的落点。{@code looped} 表示只剩重试环，不能把它收成成功。 */
  private record ResumeCursor(String nodeId, boolean looped) {
    private static ResumeCursor at(String nodeId) {
      return new ResumeCursor(nodeId, false);
    }

    private static ResumeCursor loop() {
      return new ResumeCursor(null, true);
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
