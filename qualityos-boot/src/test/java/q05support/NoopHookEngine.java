package q05support;

import com.qualityos.core.hook.HookExecutionResult;
import com.qualityos.core.hook.LifecycleHookEngine;
import com.qualityos.core.hook.PreToolHookOutcome;
import java.util.List;

/**
 * 空 Hook 引擎（PRD-Q05 验收专用）：所有 Hook 阶段一律放行、零分发。
 *
 * <p>用具体实现而不是 mock：{@code RunCoordinator} 的终态路径会真实调用 {@code dispatchRunEnd}， 用 mock 会让「终态成功但 Hook
 * 返回 null」这类细节掩盖真实行为。
 */
final class NoopHookEngine implements LifecycleHookEngine {

  @Override
  public void reloadRules() {}

  @Override
  public PreToolHookOutcome evaluatePreTool(PreToolHookRequest request) {
    return PreToolHookOutcome.allow(List.of());
  }

  @Override
  public List<HookExecutionResult> dispatchPostTool(PostToolHookRequest request) {
    return List.of();
  }

  @Override
  public List<HookExecutionResult> dispatchRunEnd(RunEndHookRequest request) {
    return List.of();
  }
}
