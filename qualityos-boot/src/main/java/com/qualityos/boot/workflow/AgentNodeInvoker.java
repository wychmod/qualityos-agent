package com.qualityos.boot.workflow;

import com.qualityos.core.agent.AgentService;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.run.DefaultSingleRunService;
import com.qualityos.core.run.RunAuditReader;
import com.qualityos.core.run.RunContext;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.run.RunMode;
import com.qualityos.core.run.RunRecord;
import com.qualityos.core.run.RunStatus;
import com.qualityos.core.run.RunStopReason;
import com.qualityos.core.schema.OutputSchemaSpec;
import com.qualityos.core.schema.QaSchemaCatalog;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.session.Session;
import com.qualityos.workflow.WorkflowAgentCall;
import com.qualityos.workflow.WorkflowAgentInvoker;
import com.qualityos.workflow.WorkflowAgentOutcome;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Duration;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;

/** 把工作流 Agent 节点接到既有运行协调器和 {@link AgentService}。 */
@Component
@ConditionalOnBean({AgentService.class, RunCoordinator.class})
public final class AgentNodeInvoker implements WorkflowAgentInvoker {

  private static final Logger LOG = LoggerFactory.getLogger(AgentNodeInvoker.class);

  /** 工作流节点子运行的入口名。 */
  private static final String WORKFLOW_ENTRY_POINT = "workflow";

  private final AgentService agents;
  private final RunCoordinator runs;
  private final RunAuditReader auditReader;

  /** Spring 装配：审计读取口可选，缺失时令牌记 0。 */
  @Autowired
  public AgentNodeInvoker(
      AgentService agents, RunCoordinator runs, ObjectProvider<RunAuditReader> auditReader) {
    this(agents, runs, auditReader == null ? null : auditReader.getIfAvailable());
  }

  /** 轻量装配：无审计读取口。 */
  public AgentNodeInvoker(AgentService agents, RunCoordinator runs) {
    this(agents, runs, (RunAuditReader) null);
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：AgentService、RunCoordinator 与 RunAuditReader 是注入的共享协作者，本类不返回它们。"
              + "撤销条件：新增暴露这些字段的 getter。")
  public AgentNodeInvoker(AgentService agents, RunCoordinator runs, RunAuditReader auditReader) {
    this.agents = agents;
    this.runs = runs;
    this.auditReader = auditReader;
  }

  @Override
  public WorkflowAgentOutcome invoke(WorkflowAgentCall call) {
    String childId = "wfc" + UUID.randomUUID().toString().replace("-", "");
    call.bindChildRun().accept(childId);
    if (cancelled(call)) {
      return new WorkflowAgentOutcome(false, true, null, "cancelled", childId, 0, 0, 0);
    }
    try {
      runs.accept(request(call, childId), childId);
    } catch (RuntimeException failure) {
      LOG.debug("workflow child accept failed: {}", safe(failure.getMessage()));
      return new WorkflowAgentOutcome(
          false, false, null, safe(failure.getMessage()), childId, 0, 0, 0);
    }
    runs.publishAccepted(childId);
    String text = null;
    String error = null;
    ProjectContext scope = ProjectContext.ofOrDefault(call.projectId(), call.env());
    try (ProjectContextHolder.Scope ignoredProject = ProjectContextHolder.open(scope);
        RunContext.Scope ignoredRun = RunContext.open(runs.context(childId))) {
      // AGENT_NODE 声明的 outputSchema 必须挂到子运行的 RunContext：068 的终态校验经
      // PromptBuilder.effectiveOutputSchema 读它，缺了这一步子运行自身零结构约束、零纠偏。
      applyOutputSchema(call.outputSchema());
      try {
        text =
            agents.process(
                new Session(childId, call.agentName(), "workflow", userId()), call.prompt());
      } catch (RuntimeException failure) {
        failUnfinishedChild(childId, failure);
        LOG.debug("workflow child run failed: {}", safe(failure.getMessage()));
        error = safe(failure.getMessage());
      }
      if (error == null) {
        completeUnfinishedChild(childId);
      }
      if (error == null && isBlank(text)) {
        error = "Agent 没有返回文本";
      }
    }
    long[] usage = usageOf(childId);
    boolean stopped = cancelled(call) || childStopped(childId);
    if (stopped) {
      return new WorkflowAgentOutcome(
          false, true, null, "cancelled", childId, (int) usage[0], (int) usage[1], (int) usage[2]);
    }
    if (error != null) {
      return new WorkflowAgentOutcome(
          false, false, null, error, childId, (int) usage[0], (int) usage[1], (int) usage[2]);
    }
    return new WorkflowAgentOutcome(
        true, false, text, null, childId, (int) usage[0], (int) usage[1], (int) usage[2]);
  }

  private static void applyOutputSchema(String schemaName) {
    RunContext context = RunContext.current();
    if (context == null || schemaName == null || schemaName.isBlank()) {
      return;
    }
    OutputSchemaSpec spec = QaSchemaCatalog.shared().resolve(schemaName);
    context.outputSchema(spec);
  }

  private void failUnfinishedChild(String childId, RuntimeException failure) {
    RunRecord record = runs.find(childId).orElse(null);
    if (record == null || record.status().isTerminal()) {
      return;
    }
    try {
      runs.fail(childId, failure);
    } catch (RuntimeException ignored) {
      LOG.debug("workflow child fail convergence failed: {}", safe(ignored.getMessage()));
    }
  }

  /**
   * 节点正常返回却仍停在 {@code ACCEPTED}/{@code RUNNING} 时补一次自然收尾。
   *
   * <p>{@code AgentService} 在运行上下文存在时本会自己写终态，但 {@code markRunning} 返回 false 等分支会直接返回空串而不迁移终态；留着
   * {@code RUNNING} 会被看门狗在截止时间后收成 {@code TIMED_OUT}——把「已经跑完的节点」记成超时。已终态（CANCELLED / TIMED_OUT /
   * FAILED） 与交互挂起（{@code WAITING_INPUT}，等待恢复，不能在这里收尾）原样保留。
   */
  private void completeUnfinishedChild(String childId) {
    RunRecord record = runs.find(childId).orElse(null);
    if (record == null || !inFlight(record.status())) {
      return;
    }
    try {
      runs.complete(childId, RunStopReason.NATURAL);
    } catch (RuntimeException ignored) {
      LOG.debug("workflow child completion convergence failed: {}", safe(ignored.getMessage()));
    }
  }

  /** 还在受理或运行中：既未终态，也未挂起等待人工输入。 */
  private static boolean inFlight(RunStatus status) {
    return status == RunStatus.ACCEPTED || status == RunStatus.RUNNING;
  }

  private boolean childStopped(String childId) {
    RunRecord record = runs.find(childId).orElse(null);
    if (record == null) {
      return false;
    }
    return record.status() == RunStatus.CANCELLED || record.status() == RunStatus.TIMED_OUT;
  }

  private long[] usageOf(String childId) {
    if (auditReader == null) {
      return new long[3];
    }
    try {
      RunAuditReader.RunAuditSnapshot snapshot = auditReader.readByRunId(childId);
      if (snapshot == null) {
        return new long[3];
      }
      var usage = DefaultSingleRunService.aggregateUsage(snapshot.llmCalls());
      return new long[] {
        zeroIfNull(usage.promptTokens()),
        zeroIfNull(usage.completionTokens()),
        zeroIfNull(usage.cacheReadTokens())
      };
    } catch (RuntimeException failure) {
      LOG.debug("workflow child usage read failed: {}", safe(failure.getMessage()));
      return new long[3];
    }
  }

  private static long zeroIfNull(Integer value) {
    return value == null || value < 0 ? 0L : value.longValue();
  }

  private static boolean cancelled(WorkflowAgentCall call) {
    return call.cancelled() != null && call.cancelled().getAsBoolean();
  }

  private static boolean isBlank(String text) {
    return text == null || text.isBlank();
  }

  /**
   * 受理这次节点调用。
   *
   * <p>模式跟随调用方线程上的运行：评测批跑（{@code RunMode.EVAL}）与试跑（{@code PREFLIGHT}）里的 Agent 节点必须继承同一套隔离语义，不能退回
   * {@code NORMAL}——否则节点内的记忆提取与外发 Hook 照常触发，评测/试跑的「零副作用」边界被打破。
   *
   * <p>截止时间取调用方运行的剩余预算，而不是新建一个 60 秒默认窗口：Q05 已明确取消同步时代的 60 秒上限，工作流节点的时长由工作流自己的 {@code
   * maxTimeoutSeconds} 约束；这里另起默认窗口会把长节点的收尾写成 {@code TIMED_OUT}。调用方没有评测运行预算时退回协调器默认值。
   */
  private RunCoordinator.Request request(WorkflowAgentCall call, String childId) {
    RunContext caller = RunContext.current();
    RunMode mode = caller == null || caller.mode() == null ? RunMode.NORMAL : caller.mode();
    return new RunCoordinator.Request(
        childId,
        call.agentName(),
        WORKFLOW_ENTRY_POINT,
        mode,
        userId(),
        call.traceId(),
        remainingBudget(caller),
        call.workflowRunId());
  }

  /** 调用方运行的剩余预算；无调用方运行或未设截止时间时返回 null，由协调器套默认值。 */
  private Duration remainingBudget(RunContext caller) {
    RunMode mode = caller == null ? null : caller.mode();
    if (caller == null || caller.deadlineAt() == null || mode != RunMode.EVAL) {
      return null;
    }
    Duration left = Duration.between(runs.clock().instant(), caller.deadlineAt());
    return left.isNegative() || left.isZero() ? Duration.ofSeconds(1) : left;
  }

  private static String userId() {
    Principal principal = PrincipalContext.currentOrNull();
    if (principal == null || principal.id() == null || principal.id().isBlank()) {
      return "workflow";
    }
    return principal.id();
  }

  private static String safe(String value) {
    if (value == null) {
      return "";
    }
    return value.replaceAll("[\r\n]", "_");
  }
}
