package com.qualityos.core.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;

/** 运行变量里的保留字段。用户可见视图会去掉这些字段。 */
public final class WorkflowVars {

  /** 续跑次数。写在 vars_json 里，避免给 V30 增加列。 */
  public static final String RESUME_COUNT = "__qosResumeCount";

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private WorkflowVars() {}

  /** 从变量 JSON 读出续跑次数。缺失或损坏时为 0。 */
  public static int resumeCount(String varsJson) {
    JsonNode node = read(varsJson);
    if (node == null || !node.has(RESUME_COUNT)) {
      return 0;
    }
    JsonNode value = node.get(RESUME_COUNT);
    if (value == null || !value.canConvertToInt()) {
      return 0;
    }
    int count = value.asInt();
    if (count < 0) {
      return 0;
    }
    return count;
  }

  /** 写回续跑次数，保留其余字段。 */
  public static String withResumeCount(String varsJson, int count) {
    ObjectNode object = object(varsJson);
    object.put(RESUME_COUNT, count);
    try {
      return MAPPER.writeValueAsString(object);
    } catch (IOException failure) {
      throw new IllegalStateException("无法写入工作流变量", failure);
    }
  }

  /** 去掉保留字段后的用户变量。空对象返回 null。 */
  public static String userVars(String varsJson) {
    ObjectNode object = object(varsJson);
    object.remove(RESUME_COUNT);
    if (object.isEmpty()) {
      return null;
    }
    try {
      return MAPPER.writeValueAsString(object);
    } catch (IOException failure) {
      return varsJson;
    }
  }

  private static JsonNode read(String varsJson) {
    if (varsJson == null || varsJson.isBlank()) {
      return null;
    }
    try {
      return MAPPER.readTree(varsJson);
    } catch (IOException failure) {
      return null;
    }
  }

  private static ObjectNode object(String varsJson) {
    JsonNode node = read(varsJson);
    if (node instanceof ObjectNode object) {
      return object.deepCopy();
    }
    return MAPPER.createObjectNode();
  }
}
