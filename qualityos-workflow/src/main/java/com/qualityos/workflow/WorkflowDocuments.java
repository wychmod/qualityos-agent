package com.qualityos.workflow;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.workflow.RetryLoopEdgeSpec;
import com.qualityos.core.workflow.WorkflowBudget;
import com.qualityos.core.workflow.WorkflowDefinition;
import com.qualityos.core.workflow.WorkflowEdgeSpec;
import com.qualityos.core.workflow.WorkflowNodeSpec;
import com.qualityos.core.workflow.WorkflowNodeType;
import com.qualityos.core.workflow.WorkflowValidationException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

/** 把 YAML 或 JSON 工作流文档解析成定义。拒绝 YAML 炸弹与重复键。 */
public final class WorkflowDocuments {

  /** 内置模板在定义表里使用的项目标识。 */
  public static final String BUILTIN_PROJECT = "builtin";

  private static final int MAX_ALIASES = 50;
  private static final int MAX_DEPTH = 64;
  private static final int MAX_CODE_POINTS = 5 * 1024 * 1024;
  private static final int DEFAULT_VERSION = 1;
  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** 解析一份文档。{@code builtin} 为真时项目固定为内置项目。 */
  public WorkflowDefinition parse(String projectId, String document, boolean builtin) {
    if (document == null || document.isBlank()) {
      throw new WorkflowValidationException("工作流定义不能为空");
    }
    Object loaded = load(document);
    if (!(loaded instanceof Map<?, ?> raw)) {
      throw new WorkflowValidationException("工作流定义必须是对象");
    }
    Map<String, Object> root = castMap(raw);
    String name = text(root.get("name"));
    if (name == null) {
      throw new WorkflowValidationException("工作流缺少 name");
    }
    int version = integer(root.get("version"), DEFAULT_VERSION);
    String entry = text(root.get("entryNode"));
    if (entry == null) {
      throw new WorkflowValidationException("工作流缺少 entryNode");
    }
    WorkflowBudget budget = budget(root.get("budget"));
    List<WorkflowNodeSpec> nodes = nodes(root.get("nodes"));
    if (nodes.isEmpty()) {
      throw new WorkflowValidationException("工作流至少要有一个节点");
    }
    Instant now = Instant.now();
    String owner = builtin ? BUILTIN_PROJECT : projectId;
    return new WorkflowDefinition(
        "wfd" + compactId(),
        owner,
        name,
        version,
        document,
        builtin,
        entry,
        budget,
        nodes,
        edges(root.get("edges")),
        retries(root.get("retryEdges")),
        now,
        now);
  }

  /** 用已落库的标识与时间替换解析结果，图仍来自 YAML。 */
  public WorkflowDefinition hydrate(WorkflowDefinition row) {
    if (row.nodes() != null && !row.nodes().isEmpty()) {
      return row;
    }
    WorkflowDefinition parsed = parse(row.projectId(), row.definitionYaml(), row.builtin());
    return new WorkflowDefinition(
        row.id(),
        row.projectId(),
        parsed.name(),
        parsed.version(),
        row.definitionYaml(),
        row.builtin(),
        parsed.entryNode(),
        parsed.budget(),
        parsed.nodes(),
        parsed.edges(),
        parsed.retryEdges(),
        row.createdAt(),
        row.updatedAt());
  }

  private static boolean isJsonDocument(String trimmed) {
    return trimmed.startsWith("{");
  }

  private static Object load(String document) {
    String trimmed = document.stripLeading();
    if (isJsonDocument(trimmed)) {
      try {
        return MAPPER.readValue(document, Object.class);
      } catch (JsonProcessingException failure) {
        throw new WorkflowValidationException("JSON 工作流无法解析");
      }
    }
    LoaderOptions options = new LoaderOptions();
    options.setAllowDuplicateKeys(false);
    options.setAllowRecursiveKeys(false);
    options.setMaxAliasesForCollections(MAX_ALIASES);
    options.setNestingDepthLimit(MAX_DEPTH);
    options.setCodePointLimit(MAX_CODE_POINTS);
    try {
      return new Yaml(new SafeConstructor(options)).load(document);
    } catch (YAMLException failure) {
      throw new WorkflowValidationException("YAML 工作流无法解析");
    }
  }

  private static WorkflowBudget budget(Object raw) {
    if (!(raw instanceof Map<?, ?> map)) {
      return WorkflowBudget.unlimited();
    }
    Map<String, Object> values = castMap(map);
    return new WorkflowBudget(
        integerOrNull(values.get("maxTotalTokens")),
        integerOrNull(values.get("maxTimeoutSeconds")));
  }

  private static List<WorkflowNodeSpec> nodes(Object raw) {
    List<WorkflowNodeSpec> nodes = new ArrayList<>();
    for (Map<String, Object> item : maps(raw)) {
      String id = text(item.get("id"));
      String typeName = text(item.get("type"));
      if (id == null || typeName == null) {
        throw new WorkflowValidationException("节点缺少 id 或 type");
      }
      WorkflowNodeType type;
      try {
        type = WorkflowNodeType.valueOf(typeName);
      } catch (IllegalArgumentException failure) {
        throw new WorkflowValidationException("未知节点类型: " + typeName);
      }
      boolean capture = capture(item, text(item.get("toolName")));
      nodes.add(
          new WorkflowNodeSpec(
              id,
              type,
              text(item.get("toolName")),
              json(item.get("toolArgs")),
              capture,
              text(item.get("agentName")),
              text(item.get("outputSchema")),
              text(item.get("promptTemplate")),
              cases(item.get("cases")),
              text(item.get("defaultTarget")),
              strings(item.get("branches")),
              integer(item.get("maxParallelBranches"), 0)));
    }
    return nodes;
  }

  private static boolean capture(Map<String, Object> item, String toolName) {
    Object raw = item.get("captureFailureAsOutput");
    if (raw instanceof Boolean flag) {
      return flag;
    }
    return "shell".equals(toolName);
  }

  private static List<WorkflowNodeSpec.Case> cases(Object raw) {
    List<WorkflowNodeSpec.Case> cases = new ArrayList<>();
    for (Map<String, Object> item : maps(raw)) {
      cases.add(new WorkflowNodeSpec.Case(text(item.get("when")), text(item.get("target"))));
    }
    return cases;
  }

  private static List<WorkflowEdgeSpec> edges(Object raw) {
    List<WorkflowEdgeSpec> edges = new ArrayList<>();
    for (Map<String, Object> item : maps(raw)) {
      edges.add(new WorkflowEdgeSpec(text(item.get("from")), text(item.get("to"))));
    }
    return edges;
  }

  private static List<RetryLoopEdgeSpec> retries(Object raw) {
    List<RetryLoopEdgeSpec> edges = new ArrayList<>();
    for (Map<String, Object> item : maps(raw)) {
      if (!item.containsKey("maxAttempts")) {
        throw new WorkflowValidationException("retryEdges 缺少 maxAttempts");
      }
      edges.add(
          new RetryLoopEdgeSpec(
              text(item.get("from")),
              text(item.get("to")),
              text(item.get("condition")),
              integer(item.get("maxAttempts"), 0),
              bool(item.get("rollbackWorkspaceOnExhaust"))));
    }
    return edges;
  }

  private static List<Map<String, Object>> maps(Object raw) {
    List<Map<String, Object>> items = new ArrayList<>();
    if (!(raw instanceof List<?> list)) {
      return items;
    }
    for (Object item : list) {
      if (!(item instanceof Map<?, ?> map)) {
        throw new WorkflowValidationException("工作流列表项必须是对象");
      }
      items.add(castMap(map));
    }
    return items;
  }

  private static List<String> strings(Object raw) {
    List<String> values = new ArrayList<>();
    if (!(raw instanceof List<?> list)) {
      return values;
    }
    for (Object item : list) {
      String text = text(item);
      if (text != null) {
        values.add(text);
      }
    }
    return values;
  }

  private static Map<String, Object> castMap(Map<?, ?> raw) {
    Map<String, Object> copy = new LinkedHashMap<>(raw.size() + 1);
    for (Map.Entry<?, ?> entry : raw.entrySet()) {
      copy.put(String.valueOf(entry.getKey()), entry.getValue());
    }
    return copy;
  }

  private static String json(Object value) {
    if (value == null) {
      return null;
    }
    try {
      return MAPPER.writeValueAsString(value);
    } catch (JsonProcessingException failure) {
      throw new WorkflowValidationException("toolArgs 无法序列化");
    }
  }

  private static String text(Object value) {
    if (value == null) {
      return null;
    }
    String text = String.valueOf(value).trim();
    if (text.isEmpty()) {
      return null;
    }
    return text;
  }

  private static int integer(Object value, int fallback) {
    if (value instanceof Number number) {
      return number.intValue();
    }
    return fallback;
  }

  private static Integer integerOrNull(Object value) {
    if (value instanceof Number number) {
      return number.intValue();
    }
    return null;
  }

  private static boolean bool(Object value) {
    return value instanceof Boolean flag && flag;
  }

  private static String compactId() {
    return UUID.randomUUID().toString().replace("-", "");
  }
}
