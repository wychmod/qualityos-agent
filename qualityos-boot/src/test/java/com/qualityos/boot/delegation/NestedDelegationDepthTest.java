package com.qualityos.boot.delegation;

import static org.assertj.core.api.Assertions.assertThat;

import com.qualityos.core.delegation.DelegationMode;
import com.qualityos.core.delegation.WorkOrderOutcome;
import com.qualityos.core.delegation.WorkOrderRequest;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.run.RunContext;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * TC-Q06-05 续：放开深度 2 之后，中间层必须真的拿到 {@code delegate_task}。
 *
 * <p>{@code delegate_task} 在工具属性里是 {@code SideEffectClass.WRITE}（它会派生一次子运行）。写成「任何 WRITE 工具都要有 025
 * 任务工作区」时，只要部署打开了 {@code parallel-write-enabled}，中间层的委派工具就会被当成宿主写入而被 {@code
 * WRITE_REQUIRES_TASK_WORKSPACE} 拦下——深度 2 在开启写入门禁的部署里永远走不通，与 PRD-Q06 FR-004 「{@code max_depth: 2}
 * 下放行再委派」冲突。委派工具是控制面动作，它写的是工单行，不是宿主工作目录。
 */
class NestedDelegationDepthTest {

  private static final String A = "qa-orchestrator";
  private static final String B = "qa-planner";
  private static final String C = "qa-generator";

  @TempDir Path tempDir;

  private DelegationBootSupport support;

  @AfterEach
  void tearDown() {
    if (support != null) {
      support.close();
    }
  }

  @Test
  @DisplayName("TC-Q06-05 深度 2 + 写入门禁开启：中间层的 delegate_task 不被当作宿主写入拒绝")
  void nestedDelegationToolIsNotGatedAsHostWrite() {
    support = new DelegationBootSupport(tempDir.resolve("ws-nested"));
    Profile a =
        DelegationBootSupport.profile(
            A,
            List.of("read_file", Profile.TOOL_DELEGATE_TASK, Profile.TOOL_QUERY_WORK_ORDER),
            DelegationBootSupport.delegation(
                2,
                false,
                Set.of("read_file", Profile.TOOL_DELEGATE_TASK, Profile.TOOL_QUERY_WORK_ORDER),
                List.of(
                    new Profile.DelegationTargetRule(
                        B, Set.of("read_file", Profile.TOOL_DELEGATE_TASK), Set.of()))));
    Profile b =
        DelegationBootSupport.profile(
            B,
            List.of("read_file", Profile.TOOL_DELEGATE_TASK, Profile.TOOL_QUERY_WORK_ORDER),
            DelegationBootSupport.delegation(
                2,
                false,
                Set.of("read_file", Profile.TOOL_DELEGATE_TASK),
                List.of(new Profile.DelegationTargetRule(C, Set.of("read_file"), Set.of()))));
    Profile c =
        DelegationBootSupport.profile(C, List.of("read_file"), Profile.DelegationConfig.DISABLED);
    support.install(
        DelegationBootSupport.crossAgentWrite(false), support.directoryWorkspaces(), a, b, c);

    try (RunContext.Scope ignored = support.openParent("run-nested", A);
        DelegationBootSupport.ProfileScope profile = support.openProfile(A)) {
      WorkOrderOutcome outcome =
          support.service.dispatch(
              new WorkOrderRequest(
                  "key-nested",
                  B,
                  DelegationMode.SYNC,
                  "嵌套",
                  "把细活交给 C",
                  Map.of(),
                  Set.of("read_file", Profile.TOOL_DELEGATE_TASK),
                  null));

      // 中间层必须拿到委派工具，否则 max_depth=2 只是放开了名字、没放开能力。
      assertThat(outcome.workOrder().grantedTools())
          .contains("read_file", Profile.TOOL_DELEGATE_TASK);
      // 派发本身必须成功（不因「缺 Git 源仓库」被拒），工单正常收敛。
      assertThat(outcome.deduplicated()).isFalse();
      assertThat(outcome.workOrder().status().name()).isEqualTo("COMPLETED");
    }
  }
}
