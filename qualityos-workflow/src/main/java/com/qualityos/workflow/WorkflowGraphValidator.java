package com.qualityos.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.schema.QaSchemaCatalog;
import com.qualityos.core.workflow.RetryLoopEdgeSpec;
import com.qualityos.core.workflow.WorkflowDefinition;
import com.qualityos.core.workflow.WorkflowEdgeSpec;
import com.qualityos.core.workflow.WorkflowNodeSpec;
import com.qualityos.core.workflow.WorkflowNodeType;
import com.qualityos.core.workflow.WorkflowValidationException;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 两态图校验：内置模板不要求 Agent 已注册，自定义注册与启动时要求。 */
public final class WorkflowGraphValidator {

  private static final int MIN_ATTEMPTS = 1;
  private static final int MAX_ATTEMPTS = 5;
  private static final int WHITE = 0;
  private static final int GRAY = 1;
  private static final int BLACK = 2;

  private final ProfileRegistry profiles;
  private final QaSchemaCatalog schemas;
  private final ObjectMapper mapper = new ObjectMapper();

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：ProfileRegistry 与 QaSchemaCatalog 是注入的共享协作者，本类不返回它们。" + "撤销条件：新增暴露这些字段的 getter。")
  public WorkflowGraphValidator(ProfileRegistry profiles, QaSchemaCatalog schemas) {
    this.profiles = profiles;
    this.schemas = schemas == null ? QaSchemaCatalog.shared() : schemas;
  }

  /** 结构校验。{@code checkAgentExists} 为真时未知 Agent 直接拒绝。 */
  public void validate(WorkflowDefinition definition, boolean checkAgentExists) {
    if (definition == null) {
      throw new WorkflowValidationException("工作流定义为空");
    }
    Set<String> ids = nodeIds(definition);
    if (definition.entryNode() == null || !ids.contains(definition.entryNode())) {
      throw new WorkflowValidationException("入口节点不存在: " + definition.entryNode());
    }
    for (WorkflowEdgeSpec edge : definition.edges()) {
      requireNode(ids, edge.from(), "普通边起点");
      requireNode(ids, edge.to(), "普通边终点");
    }
    for (RetryLoopEdgeSpec edge : definition.retryEdges()) {
      requireNode(ids, edge.from(), "重试边起点");
      requireNode(ids, edge.to(), "重试边终点");
      if (edge.condition() == null || edge.condition().isBlank()) {
        throw new WorkflowValidationException("retryEdges 缺少 condition");
      }
      if (edge.maxAttempts() < MIN_ATTEMPTS || edge.maxAttempts() > MAX_ATTEMPTS) {
        throw new WorkflowValidationException("retryEdges.maxAttempts 必须在 1..5");
      }
    }
    for (WorkflowNodeSpec node : definition.nodes()) {
      checkNode(node, ids, checkAgentExists, null);
    }
    if (hasCycle(definition)) {
      throw new WorkflowValidationException("普通边存在隐式环");
    }
  }

  /** 启动前按变量里的 agentOverrides 再核对一次 ProfileRegistry。 */
  public void validateAgents(WorkflowDefinition definition, String varsJson) {
    JsonNode overrides = overrides(varsJson);
    for (WorkflowNodeSpec node : definition.nodes()) {
      if (node.type() != WorkflowNodeType.AGENT_NODE) {
        continue;
      }
      String agent = resolveAgent(node, overrides);
      if (agent == null || profiles == null || !profiles.exists(agent)) {
        throw new WorkflowValidationException("未知 Agent: " + agent);
      }
    }
  }

  private void checkNode(
      WorkflowNodeSpec node, Set<String> ids, boolean checkAgentExists, JsonNode overrides) {
    if (node.type() == WorkflowNodeType.AGENT_NODE) {
      if (node.agentName() == null) {
        throw new WorkflowValidationException("AGENT_NODE 缺少 agentName: " + node.id());
      }
      if (node.outputSchema() == null || !schemas.isBuiltIn(node.outputSchema())) {
        throw new WorkflowValidationException("未知 Schema: " + node.outputSchema());
      }
      if (checkAgentExists) {
        String agent = resolveAgent(node, overrides);
        if (profiles == null || !profiles.exists(agent)) {
          throw new WorkflowValidationException("未知 Agent: " + agent);
        }
      }
    }
    if (node.type() == WorkflowNodeType.DETERMINISTIC_TOOL_NODE && node.toolName() == null) {
      throw new WorkflowValidationException("工具节点缺少 toolName: " + node.id());
    }
    for (WorkflowNodeSpec.Case branch : node.cases()) {
      requireNode(ids, branch.target(), "条件分支目标");
    }
    if (node.defaultTarget() != null) {
      requireNode(ids, node.defaultTarget(), "默认分支目标");
    }
    if (node.type() == WorkflowNodeType.PARALLEL_BRANCH_NODE) {
      if (node.branches().isEmpty()) {
        throw new WorkflowValidationException("并行节点缺少 branches: " + node.id());
      }
      for (String branch : node.branches()) {
        requireNode(ids, branch, "并行分支");
      }
    }
  }

  private static String resolveAgent(WorkflowNodeSpec node, JsonNode overrides) {
    if (overrides != null && overrides.has(node.id())) {
      return overrides.get(node.id()).asText();
    }
    if (overrides != null && node.agentName() != null && overrides.has(node.agentName())) {
      return overrides.get(node.agentName()).asText();
    }
    return node.agentName();
  }

  private JsonNode overrides(String varsJson) {
    if (varsJson == null || varsJson.isBlank()) {
      return null;
    }
    try {
      JsonNode root = mapper.readTree(varsJson);
      JsonNode overrides = root.get("agentOverrides");
      if (overrides != null && overrides.isObject()) {
        return overrides;
      }
      return null;
    } catch (IOException failure) {
      throw new WorkflowValidationException("vars 不是合法 JSON");
    }
  }

  private static Set<String> nodeIds(WorkflowDefinition definition) {
    Set<String> ids = new HashSet<>(definition.nodes().size() + 1);
    for (WorkflowNodeSpec node : definition.nodes()) {
      if (node.id() == null || !ids.add(node.id())) {
        throw new WorkflowValidationException("节点标识重复或为空");
      }
    }
    return ids;
  }

  private static void requireNode(Set<String> ids, String nodeId, String role) {
    if (nodeId == null || !ids.contains(nodeId)) {
      throw new WorkflowValidationException("悬空节点 (" + role + "): " + nodeId);
    }
  }

  /**
   * 隐式环检测覆盖引擎真正会跟随的全部无计数边。
   *
   * <p>「普通流转边」不只是 {@code edges}：条件门的 {@code cases[].target} / {@code defaultTarget} 在 {@code
   * route()} 里直接跳转，并行节点的 {@code branches} 在并行节点内部递归执行——三条都不计入 {@code retryEdges} 的有界次数。只检查 {@code
   * edges} 时，{@code gate --default--> work --edge--> gate} 这类定义能通过校验，运行期无限循环；并行节点把自己列为分支则会
   * 无限递归。因此这里统一按「普通边 ∪ 条件门目标 ∪ 并行分支」建图。
   */
  private static boolean hasCycle(WorkflowDefinition definition) {
    Map<String, List<String>> next = new HashMap<>(definition.nodes().size() + 1);
    for (WorkflowNodeSpec node : definition.nodes()) {
      next.put(node.id(), new ArrayList<>(4));
    }
    for (WorkflowEdgeSpec edge : definition.edges()) {
      next.get(edge.from()).add(edge.to());
    }
    for (WorkflowNodeSpec node : definition.nodes()) {
      for (WorkflowNodeSpec.Case branch : node.cases()) {
        addIfPresent(next, node.id(), branch.target());
      }
      addIfPresent(next, node.id(), node.defaultTarget());
      for (String parallelBranch : node.branches()) {
        addIfPresent(next, node.id(), parallelBranch);
      }
    }
    Map<String, Integer> color = new HashMap<>(next.size() + 1);
    for (String id : next.keySet()) {
      if (visit(id, next, color)) {
        return true;
      }
    }
    return false;
  }

  /** 只连真实存在的目标：悬空引用另有 {@code requireNode} 报错，这里不制造额外的假环。 */
  private static void addIfPresent(Map<String, List<String>> next, String from, String to) {
    if (from == null || to == null) {
      return;
    }
    List<String> targets = next.get(from);
    if (targets == null || !next.containsKey(to)) {
      return;
    }
    if (!targets.contains(to)) {
      targets.add(to);
    }
  }

  private static boolean visit(
      String id, Map<String, List<String>> next, Map<String, Integer> color) {
    int state = color.getOrDefault(id, WHITE);
    if (state == GRAY) {
      return true;
    }
    if (state == BLACK) {
      return false;
    }
    color.put(id, GRAY);
    for (String target : next.getOrDefault(id, List.of())) {
      if (visit(target, next, color)) {
        return true;
      }
    }
    color.put(id, BLACK);
    return false;
  }
}
