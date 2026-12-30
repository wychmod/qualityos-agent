package com.qualityos.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.schema.QaSchemaCatalog;
import com.qualityos.core.workflow.WorkflowDefinition;
import com.qualityos.core.workflow.WorkflowValidationException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * TC-Q07-01：隐式环必须在注册期被拒。
 *
 * <p>工作流里的「普通流转边」不止 {@code edges}：条件门的 {@code cases[].target} / {@code defaultTarget} 与并行节点的 {@code
 * branches} 同样是引擎在不计数、不设上限的情况下会跟着走的边。这些边成环时运行期会无界循环（并行自引用还会直接栈溢出）， 因此必须在注册期就拒绝。
 */
class WorkflowImplicitCycleValidationTest {

  private static final String GATE =
      "{\"verdict\":\"PASS\",\"summary\":\"ok\",\"blockers\":[],\"metrics\":{},\"evidenceRefs\":[]}";

  @Test
  @DisplayName("条件门默认分支与普通边成环：注册期必须 400，不得进入执行")
  void conditionGateCycleIsRejected() {
    String document =
        """
        name: gate-cycle
        version: 1
        entryNode: gate
        nodes:
          - id: gate
            type: CONDITION_GATE_NODE
            cases:
              - when: '$.verdict == "PASS"'
                target: work
            defaultTarget: work
          - id: work
            type: AGENT_NODE
            agentName: qa-gate
            outputSchema: qa.quality_gate.v1
            promptTemplate: work
        edges:
          - from: work
            to: gate
        """;

    WorkflowDefinition parsed = new WorkflowDocuments().parse("order", document, false);
    assertThat(parsed.nodes()).hasSize(2);
    assertThatThrownBy(() -> validator().validate(parsed, false))
        .isInstanceOf(WorkflowValidationException.class)
        .hasMessageContaining("环");
  }

  @Test
  @DisplayName("并行节点把自己列为分支：注册期必须拒绝，运行期会无限递归")
  void parallelSelfReferenceIsRejected() {
    String document =
        """
        name: parallel-self
        version: 1
        entryNode: fanout
        nodes:
          - id: fanout
            type: PARALLEL_BRANCH_NODE
            branches: [fanout, leaf]
            maxParallelBranches: 2
          - id: leaf
            type: AGENT_NODE
            agentName: qa-gate
            outputSchema: qa.quality_gate.v1
            promptTemplate: leaf
        """;

    assertThatThrownBy(
            () ->
                validator()
                    .validate(new WorkflowDocuments().parse("order", document, false), false))
        .isInstanceOf(WorkflowValidationException.class)
        .hasMessageContaining("环");
  }

  @Test
  @DisplayName("条件门分支成环的合法无环定义不受影响")
  void acyclicGateBranchesStillValidate() {
    String document =
        """
        name: gate-ok
        version: 1
        entryNode: gate
        nodes:
          - id: gate
            type: CONDITION_GATE_NODE
            cases:
              - when: '$.verdict == "PASS"'
                target: work
            defaultTarget: heal
          - id: work
            type: AGENT_NODE
            agentName: qa-gate
            outputSchema: qa.quality_gate.v1
            promptTemplate: work
          - id: heal
            type: AGENT_NODE
            agentName: qa-healer
            outputSchema: qa.quality_gate.v1
            promptTemplate: heal
        retryEdges:
          - from: heal
            to: gate
            condition: '$.summary != null'
            maxAttempts: 2
        """;

    assertThat(new WorkflowDocuments().parse("order", document, false).nodes()).hasSize(3);
    validator().validate(new WorkflowDocuments().parse("order", document, false), false);
  }

  private static WorkflowGraphValidator validator() {
    ProfileRegistry profiles =
        new ProfileRegistry() {
          @Override
          public boolean exists(String name) {
            return name != null;
          }
        };
    return new WorkflowGraphValidator(profiles, QaSchemaCatalog.shared());
  }
}
