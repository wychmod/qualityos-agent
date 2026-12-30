package com.qualityos.tool.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** 校验 14 域 QA MCP 工具名、Schema、注解、错误码、凭据引用和图片类型。 */
public final class McpContractHarness {

  private static final Pattern TOOL_NAME =
      Pattern.compile(
          "^(case|design|git|ui|api|data|precision|perf|chaos|sec|obs|metrics|env|report)\\.[a-z][a-z0-9_]*$");

  private static final Set<String> ERROR_CODES =
      Set.of(
          "INVALID_PARAM",
          "AUTH_DENIED",
          "ENV_UNAVAILABLE",
          "TARGET_TIMEOUT",
          "BUSINESS_ASSERTION_FAILED");

  private static final Set<String> IMAGE_TYPES = Set.of("image/png", "image/jpeg", "image/webp");

  private static final int ASCII_CASE_OFFSET = 'a' - 'A';

  private static final String ENV_PREFIX = "env:";

  private static final String CONFIG_PREFIX = "config:";

  private static final String SECRET_TOKEN = "token";

  private static final String SECRET_WORD = "secret";

  private static final String SECRET_PASSWORD = "password";

  private static final String SECRET_CREDENTIAL = "credential";

  private static final String SECRET_API_KEY = "api_key";

  private static final String SECRET_APIKEY = "apikey";

  private static final ObjectMapper MAPPER = new ObjectMapper();

  public McpContractReport verify(McpContractServer server) {
    List<McpContractViolation> violations = new ArrayList<>();
    if (server == null) {
      violations.add(violation(McpContractRule.SERVER, "", "服务快照不能为空", "提供至少一个服务定义后再校验"));
      return new McpContractReport("", "FAIL", violations);
    }
    checkCredentials(server, violations);
    for (McpContractTool tool : server.tools()) {
      checkTool(tool, violations);
    }
    String status = violations.isEmpty() ? "PASS" : "FAIL";
    return new McpContractReport(server.name(), status, violations);
  }

  private static void checkCredentials(
      McpContractServer server, List<McpContractViolation> violations) {
    if (server.credentialRef() != null && !server.credentialRef().isBlank()) {
      if (!safeReference(server.credentialRef())) {
        violations.add(
            violation(
                McpContractRule.CREDENTIAL,
                server.name(),
                "credentialRef 必须是 env: 或 config: 引用",
                "改成 env:NAME 或 config:NAME，不要写明文"));
      }
    }
    for (var entry : server.env().entrySet()) {
      if (secretKey(entry.getKey()) && !safeReference(entry.getValue())) {
        violations.add(
            violation(
                McpContractRule.CREDENTIAL,
                server.name(),
                "环境变量 " + entry.getKey() + " 的值必须是 env: 或 config: 引用",
                "把明文改成 env: 或 config: 引用"));
      }
    }
  }

  private static void checkTool(McpContractTool tool, List<McpContractViolation> violations) {
    if (tool == null) {
      violations.add(
          violation(
              McpContractRule.TOOL_NAME, "", "工具名必须是 <domain>.<verb>_<noun>", "使用 14 个域前缀和小写蛇形动作"));
      return;
    }
    String name = tool.name() == null ? "" : tool.name();
    if (!named(name)) {
      violations.add(
          violation(
              McpContractRule.TOOL_NAME,
              name,
              "工具名必须是 <domain>.<verb>_<noun>",
              "使用 14 个域前缀和小写蛇形动作"));
    }
    if (!objectSchema(tool.inputSchemaJson())) {
      violations.add(
          violation(
              McpContractRule.INPUT_SCHEMA,
              name,
              "inputSchema 必须是 type=object 的 JSON Schema",
              "补上 {\"type\":\"object\"} 且能被 JSON 解析"));
    }
    if (!annotated(tool)) {
      violations.add(
          violation(
              McpContractRule.ANNOTATIONS,
              name,
              "readOnlyHint、destructiveHint、idempotentHint 都必须显式给出",
              "三个布尔注解都写成 true 或 false"));
    }
    checkErrors(tool, violations);
    checkImages(tool, violations);
  }

  private static void checkErrors(McpContractTool tool, List<McpContractViolation> violations) {
    if (tool.errorCodes() == null) {
      return;
    }
    if (tool.errorCodes().isEmpty()) {
      violations.add(
          violation(McpContractRule.ERROR_CODE, tool.name(), "声明了错误码但列表为空", "至少给出一个允许的 errorCode"));
      return;
    }
    for (String code : tool.errorCodes()) {
      if (!ERROR_CODES.contains(code)) {
        violations.add(
            violation(
                McpContractRule.ERROR_CODE,
                tool.name(),
                "不允许的错误码 " + code,
                "只能使用 INVALID_PARAM、AUTH_DENIED、ENV_UNAVAILABLE、TARGET_TIMEOUT、BUSINESS_ASSERTION_FAILED"));
      }
    }
  }

  private static void checkImages(McpContractTool tool, List<McpContractViolation> violations) {
    if (tool.imageMimeTypes() == null) {
      return;
    }
    for (String mime : tool.imageMimeTypes()) {
      if (!IMAGE_TYPES.contains(mime)) {
        violations.add(
            violation(
                McpContractRule.IMAGE_MIME,
                tool.name(),
                "不允许的图片类型 " + mime,
                "只使用 image/png、image/jpeg 或 image/webp"));
      }
    }
  }

  private static boolean named(String name) {
    return name != null && TOOL_NAME.matcher(name).matches();
  }

  private static boolean objectSchema(String json) {
    if (json == null || json.isBlank()) {
      return false;
    }
    try {
      JsonNode node = MAPPER.readTree(json);
      if (node == null || !node.isObject()) {
        return false;
      }
      return "object".equals(node.path("type").asText());
    } catch (JsonProcessingException ex) {
      return false;
    }
  }

  private static boolean annotated(McpContractTool tool) {
    if (tool.readOnlyHint() == null) {
      return false;
    }
    if (tool.destructiveHint() == null) {
      return false;
    }
    return tool.idempotentHint() != null;
  }

  private static boolean safeReference(String value) {
    if (value == null) {
      return false;
    }
    if (value.startsWith(ENV_PREFIX)) {
      return true;
    }
    return value.startsWith(CONFIG_PREFIX);
  }

  private static boolean secretKey(String key) {
    if (key == null || key.isBlank()) {
      return false;
    }
    return mentionsSecret(asciiFold(key));
  }

  private static boolean mentionsSecret(String folded) {
    if (folded.contains(SECRET_TOKEN)) {
      return true;
    }
    if (folded.contains(SECRET_WORD)) {
      return true;
    }
    if (folded.contains(SECRET_PASSWORD)) {
      return true;
    }
    if (folded.contains(SECRET_CREDENTIAL)) {
      return true;
    }
    if (folded.contains(SECRET_API_KEY)) {
      return true;
    }
    return folded.contains(SECRET_APIKEY);
  }

  private static String asciiFold(String value) {
    StringBuilder folded = new StringBuilder(value.length());
    for (int index = 0; index < value.length(); index++) {
      char ch = value.charAt(index);
      if (ch >= 'A' && ch <= 'Z') {
        folded.append((char) (ch + ASCII_CASE_OFFSET));
      } else {
        folded.append(ch);
      }
    }
    return folded.toString();
  }

  private static McpContractViolation violation(
      McpContractRule rule, String toolName, String message, String remediation) {
    return new McpContractViolation(
        rule.name(), toolName == null ? "" : toolName, message, remediation);
  }
}
