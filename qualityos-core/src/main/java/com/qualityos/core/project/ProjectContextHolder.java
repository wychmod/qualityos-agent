package com.qualityos.core.project;

import com.qualityos.core.trace.TraceContext;
import org.slf4j.MDC;

/**
 * 当前线程的活动 {@link ProjectContext} 持有者（PRD-Q02）。
 *
 * <p>与 {@link com.qualityos.core.run.RuntimeContextSnapshot} 协作实现跨虚拟线程、并行工具批次、子 Agent 委派与异步 Hook
 * 的显式传播；进入作用域时同步将 {@code projectId} 与 {@code env} 写入 SLF4J MDC，关闭时严格恢复目标线程原值（严禁使用 {@code
 * InheritableThreadLocal}）。
 */
public final class ProjectContextHolder {

  private static final ThreadLocal<ProjectContext> CURRENT = new ThreadLocal<>();

  private ProjectContextHolder() {}

  /** 取当前线程的项目上下文；未显式打开作用域时返回 {@link ProjectContext#DEFAULT}。 */
  public static ProjectContext current() {
    ProjectContext value = CURRENT.get();
    return value == null ? ProjectContext.DEFAULT : value;
  }

  /** 取当前线程原始上下文（未打开作用域时返回 null，供快照精确恢复）。 */
  public static ProjectContext currentOrNull() {
    return CURRENT.get();
  }

  /** 在当前线程打开给定上下文作用域；null 表示保持未显式绑定（但清理 MDC 避免沿用脏值）。 */
  public static Scope open(ProjectContext context) {
    ProjectContext previous = CURRENT.get();
    String previousProjectMdc = MDC.get(TraceContext.MDC_PROJECT_ID);
    String previousEnvMdc = MDC.get(TraceContext.MDC_ENV);
    apply(context);
    return new Scope(previous, previousProjectMdc, previousEnvMdc);
  }

  /** 清理当前线程上下文与 MDC 投影（测试收尾防串味用）。 */
  public static void clear() {
    CURRENT.remove();
    MDC.remove(TraceContext.MDC_PROJECT_ID);
    MDC.remove(TraceContext.MDC_ENV);
  }

  private static void apply(ProjectContext context) {
    if (context == null) {
      CURRENT.remove();
      MDC.remove(TraceContext.MDC_PROJECT_ID);
      MDC.remove(TraceContext.MDC_ENV);
    } else {
      CURRENT.set(context);
      MDC.put(TraceContext.MDC_PROJECT_ID, context.projectId());
      MDC.put(TraceContext.MDC_ENV, context.env());
    }
  }

  /** 可嵌套的作用域句柄，退出时恢复先前的 ThreadLocal 与 MDC 状态。 */
  public static final class Scope implements AutoCloseable {

    private final ProjectContext previous;
    private final String previousProjectMdc;
    private final String previousEnvMdc;

    private Scope(ProjectContext previous, String previousProjectMdc, String previousEnvMdc) {
      this.previous = previous;
      this.previousProjectMdc = previousProjectMdc;
      this.previousEnvMdc = previousEnvMdc;
    }

    @Override
    public void close() {
      if (previous == null) {
        CURRENT.remove();
      } else {
        CURRENT.set(previous);
      }
      restoreMdc(TraceContext.MDC_PROJECT_ID, previousProjectMdc);
      restoreMdc(TraceContext.MDC_ENV, previousEnvMdc);
    }

    private static void restoreMdc(String key, String value) {
      if (value == null) {
        MDC.remove(key);
      } else {
        MDC.put(key, value);
      }
    }
  }
}
