package com.qualityos.core.checkpoint.verify;

import com.qualityos.core.checkpoint.CheckpointPayload;
import com.qualityos.core.checkpoint.ResumeContext;
import com.qualityos.core.delegation.WorkOrder;
import com.qualityos.core.delegation.WorkOrderStore;
import com.qualityos.core.filechange.FileChangeRecord;
import com.qualityos.core.filechange.FileChangeStore;
import com.qualityos.core.filechange.TaskWorkspace;
import com.qualityos.core.filechange.TaskWorkspaceStore;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.run.RunRecord;
import com.qualityos.core.run.RunStore;
import com.qualityos.core.session.Session;
import com.qualityos.core.session.SessionManager;
import com.qualityos.core.task.SessionTodoItem;
import com.qualityos.core.task.SessionTodoStore;
import com.qualityos.core.tool.ToolGrant;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.List;

/**
 * 生产装配的现场事实采集（058）。
 *
 * <p>每个端口都<b>单独可选</b>：轻量装配（单测、未开某能力的部署）缺少哪一个，就把对应的 {@code *Resolved} 标记置为 {@code
 * false}，让检查项如实跳过；端口在却读不出对象时（会话被删、工作区被清理）标记仍为 {@code true}、值为 {@code null}，交给检查项按「现场丢了」拦下。
 * 这两种情况必须分开，否则「没有端口」会被误报成「现场被破坏」。
 *
 * <p><b>只读</b>：本类只查存储与内存索引，不写任何东西、不触发任何工具，因此可以在恢复前的请求线程里直接调用。
 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification =
        "确认误报：七个端口都是装配根注入的共享协作者（存储接口与只读索引），"
            + "构造注入共享同一引用正是依赖注入的意图；本类不返回它们，也不暴露其内部集合。撤销条件：新增暴露这些字段的 getter。")
public final class DefaultResumeFactsCollector implements ResumeFactsCollector {

  private final RunStore runStore;
  private final SessionManager sessionManager;
  private final ProfileRegistry profileRegistry;
  private final TaskWorkspaceStore workspaceStore;
  private final FileChangeStore fileChangeStore;
  private final WorkOrderStore workOrderStore;
  private final SessionTodoStore todoStore;

  /**
   * @param runStore 运行记录读取口（可空）
   * @param sessionManager 会话读取口（可空）
   * @param profileRegistry Agent 注册表（可空）
   * @param workspaceStore 任务工作区读取口（可空）
   * @param fileChangeStore 文件变更记录读取口（可空）
   * @param workOrderStore 子工单读取口（可空）
   * @param todoStore 会话待办读取口（可空）
   */
  public DefaultResumeFactsCollector(
      RunStore runStore,
      SessionManager sessionManager,
      ProfileRegistry profileRegistry,
      TaskWorkspaceStore workspaceStore,
      FileChangeStore fileChangeStore,
      WorkOrderStore workOrderStore,
      SessionTodoStore todoStore) {
    this.runStore = runStore;
    this.sessionManager = sessionManager;
    this.profileRegistry = profileRegistry;
    this.workspaceStore = workspaceStore;
    this.fileChangeStore = fileChangeStore;
    this.workOrderStore = workOrderStore;
    this.todoStore = todoStore;
  }

  @Override
  public VerificationFacts collect(ResumeContext context) {
    if (context == null) {
      return empty(null);
    }
    String runId = context.runId();
    String sessionId = context.sessionId();
    RunRecord record =
        runId == null || runStore == null ? null : runStore.findById(runId).orElse(null);
    if (record != null && sessionId == null) {
      sessionId = record.sessionId();
    }
    Profile profile =
        record == null || profileRegistry == null
            ? null
            : profileRegistry.get(record.profileName());

    Session session = null;
    if (sessionManager != null && sessionId != null) {
      session = sessionManager.get(sessionId).orElse(null);
    }

    TaskWorkspace workspace = null;
    String workspaceId = workspaceIdOf(context);
    if (workspaceStore != null && workspaceId != null) {
      workspace = workspaceStore.findById(workspaceId).orElse(null);
    }

    List<FileChangeRecord> changes =
        fileChangeStore == null || runId == null
            ? List.of()
            : fileChangeStore.findByRunIdOrderBySeqAsc(runId);
    List<WorkOrder> childOrders =
        workOrderStore == null || runId == null
            ? List.of()
            : workOrderStore.findByParentRunId(runId);
    List<SessionTodoItem> todos =
        todoStore == null || sessionId == null ? List.of() : todoStore.get(sessionId);

    ToolGrant payloadGrant = context.payload() == null ? null : context.payload().toolGrant();
    ToolGrant grant =
        payloadGrant != null
            ? payloadGrant
            : (profile == null ? null : ToolGrant.effectiveFor(profile));

    return new VerificationFacts(
        context,
        record,
        session,
        profile,
        workspace,
        grant,
        changes,
        childOrders,
        todos,
        sessionManager != null,
        workspaceStore != null,
        fileChangeStore != null,
        workOrderStore != null,
        todoStore != null);
  }

  private static String workspaceIdOf(ResumeContext context) {
    CheckpointPayload payload = context.payload();
    String workspaceId = payload == null ? null : payload.workspaceId();
    return workspaceId == null || workspaceId.isBlank() ? null : workspaceId;
  }

  private static VerificationFacts empty(ResumeContext context) {
    return new VerificationFacts(
        context, null, null, null, null, null, List.of(), List.of(), List.of(), false, false, false,
        false, false);
  }
}
