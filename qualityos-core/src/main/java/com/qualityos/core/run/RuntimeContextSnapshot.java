package com.qualityos.core.run;

import com.qualityos.core.agent.ToolExecutionContext;
import com.qualityos.core.filechange.TaskWorkspace;
import com.qualityos.core.filechange.TaskWorkspaceContext;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.profile.ProfileContext;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.trace.TraceContext;
import com.qualityos.core.trace.TraceSnapshot;
import java.util.concurrent.Callable;

/**
 * 跨线程传播的七份上下文。提交时捕获，运行时安装，结束时恢复目标线程原来的值。
 *
 * <p>禁止依赖 {@code InheritableThreadLocal}。链路快照按既有规则在运行时递进 span。
 *
 * <p>025 起新增第 6 份 {@link TaskWorkspace}；PRD-Q02（067）新增第 7 份 {@link ProjectContext}： 项目与环境隔离维度必须在异步
 * Run、并行只读工具（021）、子 Agent 委派（023）与异步 Hook（029）中显式传播并同步投影 MDC。
 */
public record RuntimeContextSnapshot(
    TraceSnapshot trace,
    Profile profile,
    String toolAgentName,
    Principal principal,
    RunContext runContext,
    TaskWorkspace taskWorkspace,
    ProjectContext projectContext) {

  /** 018 既有五份上下文的兼容构造（无活动任务工作区、无显式项目上下文）。 */
  public RuntimeContextSnapshot(
      TraceSnapshot trace,
      Profile profile,
      String toolAgentName,
      Principal principal,
      RunContext runContext) {
    this(trace, profile, toolAgentName, principal, runContext, null, null);
  }

  /** 025 既有六份上下文的兼容构造（无显式项目上下文）。 */
  public RuntimeContextSnapshot(
      TraceSnapshot trace,
      Profile profile,
      String toolAgentName,
      Principal principal,
      RunContext runContext,
      TaskWorkspace taskWorkspace) {
    this(trace, profile, toolAgentName, principal, runContext, taskWorkspace, null);
  }

  /** 在提交线程抓取当前七份 ThreadLocal。 */
  public static RuntimeContextSnapshot capture() {
    return new RuntimeContextSnapshot(
        TraceContext.snapshot(),
        ProfileContext.current(),
        ToolExecutionContext.agentName(),
        PrincipalContext.currentOrNull(),
        RunContext.current(),
        TaskWorkspaceContext.current(),
        ProjectContextHolder.currentOrNull());
  }

  /** 安装到当前线程。关闭时逐项恢复，不清空目标线程原先就有的上下文。 */
  public Scope openInCurrentThread() {
    TraceContext.Scope traceScope = null;
    if (trace != null && !trace.isEmpty()) {
      traceScope = trace.openInCurrentThread();
    }
    Profile previousProfile = ProfileContext.replace(profile);
    String previousAgent = ToolExecutionContext.replace(toolAgentName);
    PrincipalContext.Scope principalScope = PrincipalContext.open(principal);
    RunContext.Scope runScope = RunContext.open(runContext);
    TaskWorkspaceContext.Scope workspaceScope = TaskWorkspaceContext.open(taskWorkspace);
    ProjectContextHolder.Scope projectScope = ProjectContextHolder.open(projectContext);
    return new Scope(
        traceScope,
        previousProfile,
        previousAgent,
        principalScope,
        runScope,
        workspaceScope,
        projectScope);
  }

  public Runnable wrapRunnable(Runnable task) {
    return () -> {
      try (Scope ignored = openInCurrentThread()) {
        task.run();
      }
    };
  }

  public <T> Callable<T> wrapCallable(Callable<T> task) {
    return () -> {
      try (Scope ignored = openInCurrentThread()) {
        return task.call();
      }
    };
  }

  /** 一次安装的作用域。 */
  public static final class Scope implements AutoCloseable {

    private final TraceContext.Scope traceScope;
    private final Profile previousProfile;
    private final String previousAgent;
    private final PrincipalContext.Scope principalScope;
    private final RunContext.Scope runScope;
    private final TaskWorkspaceContext.Scope workspaceScope;
    private final ProjectContextHolder.Scope projectScope;

    private Scope(
        TraceContext.Scope traceScope,
        Profile previousProfile,
        String previousAgent,
        PrincipalContext.Scope principalScope,
        RunContext.Scope runScope,
        TaskWorkspaceContext.Scope workspaceScope,
        ProjectContextHolder.Scope projectScope) {
      this.traceScope = traceScope;
      this.previousProfile = previousProfile;
      this.previousAgent = previousAgent;
      this.principalScope = principalScope;
      this.runScope = runScope;
      this.workspaceScope = workspaceScope;
      this.projectScope = projectScope;
    }

    @Override
    public void close() {
      projectScope.close();
      workspaceScope.close();
      runScope.close();
      principalScope.close();
      ToolExecutionContext.restore(previousAgent);
      ProfileContext.restore(previousProfile);
      if (traceScope != null) {
        traceScope.close();
      }
    }
  }
}
