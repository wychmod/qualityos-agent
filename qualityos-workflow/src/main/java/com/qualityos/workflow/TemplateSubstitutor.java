package com.qualityos.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.qualityos.core.workflow.WorkflowValidationException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 在 JSON 文本节点上替换 {@code {{node.field}}}。不拼接原始 JSON 字符串。 */
public final class TemplateSubstitutor {

  private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*([^{}]+?)\\s*\\}\\}");

  private final com.fasterxml.jackson.databind.ObjectMapper mapper =
      new com.fasterxml.jackson.databind.ObjectMapper();

  /** 替换一棵 JSON 树里的占位符。 */
  public JsonNode apply(JsonNode node, Map<String, JsonNode> outputs, JsonNode vars) {
    if (node == null || node.isNull()) {
      return node;
    }
    if (node.isTextual()) {
      return replaceText(node.textValue(), outputs, vars);
    }
    if (node.isObject()) {
      ObjectNode copy = node.deepCopy();
      List<String> fields = new ArrayList<>(copy.size());
      copy.fieldNames().forEachRemaining(fields::add);
      for (String field : fields) {
        copy.set(field, apply(copy.get(field), outputs, vars));
      }
      return copy;
    }
    if (node.isArray()) {
      ArrayNode copy = node.deepCopy();
      for (int i = 0; i < copy.size(); i++) {
        copy.set(i, apply(copy.get(i), outputs, vars));
      }
      return copy;
    }
    return node;
  }

  /** 把工具参数 JSON 文本做完替换后再序列化。 */
  public String applyText(String json, Map<String, JsonNode> outputs, JsonNode vars) {
    if (json == null || json.isBlank()) {
      return json;
    }
    try {
      JsonNode tree = mapper.readTree(json);
      return mapper.writeValueAsString(apply(tree, outputs, vars));
    } catch (IOException failure) {
      throw new WorkflowValidationException("模板替换失败");
    }
  }

  private JsonNode replaceText(String text, Map<String, JsonNode> outputs, JsonNode vars) {
    Matcher whole = PLACEHOLDER.matcher(text);
    if (whole.matches()) {
      JsonNode value = lookup(whole.group(1).trim(), outputs, vars);
      if (value == null || value.isMissingNode() || value.isNull()) {
        return TextNode.valueOf("");
      }
      if (value.isValueNode()) {
        return TextNode.valueOf(value.asText());
      }
      return value;
    }
    Matcher matcher = PLACEHOLDER.matcher(text);
    StringBuffer buffer = new StringBuffer();
    while (matcher.find()) {
      JsonNode value = lookup(matcher.group(1).trim(), outputs, vars);
      String rendered = "";
      if (value != null && !value.isMissingNode() && !value.isNull()) {
        rendered = value.isValueNode() ? value.asText() : value.toString();
      }
      matcher.appendReplacement(buffer, Matcher.quoteReplacement(rendered));
    }
    matcher.appendTail(buffer);
    return TextNode.valueOf(buffer.toString());
  }

  private static JsonNode lookup(String path, Map<String, JsonNode> outputs, JsonNode vars) {
    String[] parts = path.split("\\.");
    if (parts.length == 0) {
      return null;
    }
    JsonNode current;
    int start;
    if (isVarsRoot(parts[0])) {
      current = vars;
      start = 1;
    } else {
      current = outputs.get(parts[0]);
      start = 1;
    }
    for (int i = start; i < parts.length; i++) {
      if (current == null) {
        return null;
      }
      current = current.get(parts[i]);
    }
    return current;
  }

  private static boolean isVarsRoot(String head) {
    return "vars".equals(head);
  }
}
