package com.qualityos.tool.builtin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.delegation.DelegationMode;
import com.qualityos.core.delegation.DelegationService;
import com.qualityos.core.delegation.WorkOrder;
import com.qualityos.core.delegation.WorkOrderOutcome;
import com.qualityos.core.delegation.WorkOrderRequest;
import com.qualityos.core.delegation.WorkOrderStatus;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.run.RunContext;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.tool.SideEffectClass;
import com.qualityos.core.tool.ToolAttributes;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * 内置委派工具（023）：{@code delegate_task} 把只读工作交给受控子运行，{@code query_work_order} 查询工单进度。
 *
 * <p>安全边界：派工前由 {@link DelegationService} 完成深度 / 防环 / 跨 Agent 门禁 / 三方权限交集 / 配额 / 幂等校验； 子运行内调用的任何
 * 涉外工具仍 100% 强制经过 021 {@code ToolAuthorizationService} 与 24 节 {@code Sandbox.enforce}。
 *
 * <p>本工具自身不碰文件、进程或网络，没有涉外目标可供校验（见 {@code ToolSandboxWiringTest.EXEMPTIONS}）。
 */
public class DelegationTools {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final String MODE_SYNC = "SYNC";

  private static final String MODE_SYNC_LOWER = "sync";

  private static final String MODE_ASYNC = "ASYNC";

  private static final String MODE_ASYNC_LOWER = "async";

  private final DelegationService delegationService;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：协作者为注入的编排服务，本类不返回它、也不暴露其内部状态。撤销条件：新增暴露该字段的 getter。")
  public DelegationTools(DelegationService delegationService) {
    this.delegationService = delegationService;
  }

  /** 既有 6 参调用点：模式与预算留空，等价于同步工单。不是 {@code @Tool}，模型只看见 8 参入口。 */
  public String delegateTask(
      String taskTitle,
      String taskPrompt,
      String idempotencyKey,
      String targetProfileName,
      List<String> requestedTools,
      String sourceWorkOrderId) {
    return delegateTask(
        taskTitle,
        taskPrompt,
        idempotencyKey,
        targetProfileName,
        requestedTools,
        sourceWorkOrderId,
        null,
        null);
  }

  /** 把一项任务交给受控子运行。{@code mode} 留空为同步；{@code ASYNC} 需要全局与 Profile 同时放行。 */
  @Tool(
      name = "delegate_task",
      description =
          "把一项调查任务交给受控子运行。默认同步等待结果摘要；mode=ASYNC 时在预算内异步执行并立即返回 RUNNING。"
              + "子会话与子运行独立、权限为调用方、目标与委派白名单的交集，"
              + "重复提交同一 idempotency_key 不会产生第二个子运行。"
              + "子运行会按「## 结论 / ## 依据 / ## 未验证项」三段回传：结论是可执行的判断，"
              + "依据带 `路径:行号` 或引用片段，未验证项列出没做过或需人工复核的事项；"
              + "主 Agent 应据依据自行回查源文件后再引用结论，依据为「未提供」时应先补查而不是直接采信。"
              + "需要就同一批材料继续追问时，把上一张 COMPLETED 的只读工单编号填进 sourceWorkOrderId："
              + "新工单在同一子会话上追加，复用它的历史，天然看到上一轮的材料与结论"
              + "（只允许同一主会话、同一主体、只读且已完成的来源工单）")
  @ToolAttributes(readOnly = false, parallelizable = false, sideEffectClass = SideEffectClass.WRITE)
  public String delegateTask(
      @ToolParam(required = true, description = "工单标题（≤255 字符）") String taskTitle,
      @ToolParam(required = true, description = "交给子运行的明确任务指令") String taskPrompt,
      @ToolParam(required = false, description = "父运行内幂等键；留空则按请求参数派生") String idempotencyKey,
      @ToolParam(required = false, description = "目标 Agent 名；留空表示当前 Agent（跨 Agent 需门禁开启）")
          String targetProfileName,
      @ToolParam(required = false, description = "本次工单请求授权的工具名；留空取父方可委派池")
          List<String> requestedTools,
      @ToolParam(required = false, description = "续派来源工单编号；留空表示新开工单。仅限同一主会话的已完成只读工单")
          String sourceWorkOrderId,
      @ToolParam(required = false, description = "SYNC 或 ASYNC；留空为 SYNC") String mode,
      @ToolParam(required = false, description = "异步工单预算毫秒；SYNC 忽略") Long asyncBudgetMs) {
    requireRunContext();
    if (taskPrompt == null || taskPrompt.isBlank()) {
      throw new IllegalArgumentException("taskPrompt 不能为空");
    }
    WorkOrderRequest request =
        new WorkOrderRequest(
            idempotencyKey,
            targetProfileName,
            parseMode(mode),
            taskTitle,
            taskPrompt,
            Map.of(),
            requestedTools == null ? Set.of() : Set.copyOf(requestedTools),
            asyncBudgetMs,
            sourceWorkOrderId);
    WorkOrderOutcome outcome = delegationService.dispatch(request);
    return renderOutcome(outcome);
  }

  /** 查询工单进度、状态与结果摘要（只读）。 */
  @Tool(name = "query_work_order", description = "按工单标识查询受控子运行的状态、结果摘要与子运行关联（只读）")
  @ToolAttributes(
      readOnly = true,
      parallelizable = true,
      sideEffectClass = SideEffectClass.READ_ONLY)
  public String queryWorkOrder(
      @ToolParam(required = true, description = "工单标识 workOrderId") String workOrderId) {
    requireRunContext();
    if (workOrderId == null || workOrderId.isBlank()) {
      throw new IllegalArgumentException("workOrderId 不能为空");
    }
    Principal principal = PrincipalContext.currentOrNull();
    WorkOrder order = delegationService.getWorkOrder(principal, workOrderId);
    return renderOrder(order);
  }

  private static void requireRunContext() {
    RunContext context = RunContext.current();
    if (context == null) {
      throw new IllegalStateException("委派工具只能在运行上下文内使用");
    }
  }

  /** 不使用 {@code toLowerCase}：只认 SYNC / sync 与 ASYNC / async。 */
  private static DelegationMode parseMode(String mode) {
    if (mode == null || mode.isBlank()) {
      return DelegationMode.SYNC;
    }
    if (isSyncMode(mode)) {
      return DelegationMode.SYNC;
    }
    if (isAsyncMode(mode)) {
      return DelegationMode.ASYNC;
    }
    throw new IllegalArgumentException("mode 只能是 SYNC 或 ASYNC");
  }

  private static boolean isSyncMode(String mode) {
    return MODE_SYNC.equals(mode) || MODE_SYNC_LOWER.equals(mode);
  }

  private static boolean isAsyncMode(String mode) {
    return MODE_ASYNC.equals(mode) || MODE_ASYNC_LOWER.equals(mode);
  }

  private static String renderOutcome(WorkOrderOutcome outcome) {
    WorkOrder order = outcome.workOrder();
    Map<String, Object> view = baseView(order);
    view.put("deduplicated", outcome.deduplicated());
    view.put("summary", outcome.summaryForParent() == null ? "" : outcome.summaryForParent());
    return toJson(view);
  }

  private static String renderOrder(WorkOrder order) {
    Map<String, Object> view = baseView(order);
    view.put("summary", order.resultSummary() == null ? "" : order.resultSummary());
    return toJson(view);
  }

  private static Map<String, Object> baseView(WorkOrder order) {
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("workOrderId", order.workOrderId());
    view.put("status", order.status().name());
    view.put("parentRunId", order.parentRunId());
    view.put("childRunId", order.childRunId());
    view.put("childSessionId", order.childSessionId());
    view.put("targetProfileName", order.targetProfileName());
    view.put("mode", order.mode().name());
    view.put("depth", order.depth());
    view.put("grantedTools", order.grantedTools());
    view.put("activeDurationMs", order.activeDurationMs());
    view.put("errorMessage", order.errorMessage());
    return view;
  }

  private static String toJson(Map<String, Object> view) {
    try {
      return MAPPER.writeValueAsString(view);
    } catch (Exception e) {
      return "{\"workOrderId\":\""
          + view.get("workOrderId")
          + "\",\"status\":\""
          + view.get("status")
          + "\"}";
    }
  }

  /** 供契约测试核验：工单状态是否为终态。 */
  static boolean isTerminal(WorkOrderStatus status) {
    return status != null && status.isTerminal();
  }

  /** 工具名常量（与 {@code Profile.TOOL_DELEGATE_TASK} / {@code TOOL_QUERY_WORK_ORDER} 对齐）。 */
  static final String DELEGATE_TASK = Profile.TOOL_DELEGATE_TASK;

  static final String QUERY_WORK_ORDER = Profile.TOOL_QUERY_WORK_ORDER;
}
