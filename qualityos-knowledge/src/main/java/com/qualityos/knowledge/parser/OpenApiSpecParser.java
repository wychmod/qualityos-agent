package com.qualityos.knowledge.parser;

import com.qualityos.core.knowledge.KnowledgeErrorCode;
import com.qualityos.core.knowledge.KnowledgeException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 按 path + method 切分 OpenAPI，并把本地 {@code $ref} 展开。循环引用写成 {@code $circularRef}。 */
public final class OpenApiSpecParser {

  private static final String REF = "$ref";
  private static final String CIRCULAR = "$circularRef";
  private static final String REF_LIMIT = "$refLimitExceeded";
  private static final String TRUNCATED = "$truncated";
  private static final String LOCAL_PREFIX = "#/";
  private static final String POINTER_SEPARATOR = "/";
  private static final Set<String> METHODS =
      Set.of("get", "post", "put", "patch", "delete", "head", "options", "trace");

  /**
   * 单个操作展开后的结构节点上限。分层 {@code $ref} 合流（{@code A -> {B, B}}、{@code B -> {C, C}}）会指数放大： 3 KB 输入可以展开成几十
   * MB，不设上限就是一条 OOM / 本地拒绝服务路径。每个映射/数组/标量节点与数组元素都扣减额度。
   */
  private static final int MAX_EXPANDED_NODES = 20_000;

  /** {@code $ref} 链的最大嵌套深度，防止线性深链把递归 inline 打穿栈。 */
  private static final int MAX_REF_DEPTH = 64;

  /** 单个操作序列化后的 UTF-8 字节上限；远超正常 OpenAPI 操作，又远低于 5 MiB 文档上限。 */
  private static final int MAX_CHUNK_BYTES = 1024 * 1024;

  /** 映射/数组容器的结构性字节估算（括号、冒号、逗号）。 */
  private static final int STRUCTURAL_BYTES = 4;

  /** JSON 转义后单个字符的最大 UTF-8 字节数（控制字符按反斜杠 u00XX 写出为 6 字节）。 */
  private static final int MAX_ESCAPED_CHAR_BYTES = 6;

  private static final int JSON_QUOTE_BYTES = 2;
  private static final int WRAPPER_RESERVE_BYTES = 128;
  private static final int ASCII_MAX = 0x7F;
  private static final int TWO_BYTE_UTF8_MAX = 0x7FF;
  private static final int MAX_INITIAL_LIST_CAPACITY = 64;

  public List<QaPreparedChunk> parse(String content) {
    Object loaded = BoundedYaml.load(content);
    if (!(loaded instanceof Map<?, ?> spec)) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "OpenAPI 根节点必须是映射");
    }
    Object paths = spec.get("paths");
    if (!(paths instanceof Map<?, ?> pathMap) || pathMap.isEmpty()) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "OpenAPI 缺少 paths");
    }
    List<QaPreparedChunk> chunks = new ArrayList<>();
    for (Map.Entry<?, ?> pathEntry : pathMap.entrySet()) {
      appendPath(chunks, spec, String.valueOf(pathEntry.getKey()), pathEntry.getValue());
    }
    if (chunks.isEmpty()) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "OpenAPI 没有可索引的操作");
    }
    return List.copyOf(chunks);
  }

  private static void appendPath(
      List<QaPreparedChunk> chunks, Map<?, ?> spec, String apiPath, Object operations) {
    if (!(operations instanceof Map<?, ?> methods)) {
      return;
    }
    for (Map.Entry<?, ?> entry : methods.entrySet()) {
      String method = asciiLower(String.valueOf(entry.getKey()));
      if (!METHODS.contains(method) || !(entry.getValue() instanceof Map<?, ?> operation)) {
        continue;
      }
      chunks.add(operationChunk(spec, apiPath, method, operation));
    }
  }

  private static QaPreparedChunk operationChunk(
      Map<?, ?> spec, String apiPath, String method, Map<?, ?> operation) {
    Deque<String> stack = new ArrayDeque<>();
    String upperMethod = asciiUpper(method);
    int wrapperBytes =
        jsonBytesUpperBound(apiPath) + jsonBytesUpperBound(upperMethod) + WRAPPER_RESERVE_BYTES;
    int operationBytes = Math.max(0, MAX_CHUNK_BYTES - wrapperBytes);
    Budget budget = new Budget(MAX_EXPANDED_NODES, operationBytes);
    Object expanded = inline(operation, spec, stack, budget);
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("apiPath", apiPath);
    body.put("httpMethod", upperMethod);
    body.put("operation", expanded);
    String json = BoundedYaml.write(body);
    if (json.getBytes(StandardCharsets.UTF_8).length > MAX_CHUNK_BYTES) {
      throw new KnowledgeException(
          KnowledgeErrorCode.DOCUMENT_TOO_LARGE, "OpenAPI 单操作展开结果超过 1 MiB 上限");
    }
    Map<String, Object> meta = new LinkedHashMap<>();
    meta.put("httpMethod", asciiUpper(method));
    meta.put("apiPath", apiPath);
    Object operationId = operation.get("operationId");
    if (operationId != null) {
      meta.put("operationId", String.valueOf(operationId));
    }
    return new QaPreparedChunk(
        json, asciiUpper(method) + " " + apiPath, 1, lineCount(json), BoundedYaml.write(meta));
  }

  private static Object inline(Object node, Map<?, ?> root, Deque<String> stack, Budget budget) {
    if (node instanceof Map<?, ?> map) {
      Object ref = map.get(REF);
      if (ref instanceof String refText && refText.startsWith(LOCAL_PREFIX)) {
        return inlineRef(refText, root, stack, budget);
      }
      if (!budget.tryConsume(1, STRUCTURAL_BYTES)) {
        return truncated();
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      for (Map.Entry<?, ?> entry : map.entrySet()) {
        String key = String.valueOf(entry.getKey());
        if (!budget.tryConsume(0, jsonBytesUpperBound(key) + JSON_QUOTE_BYTES + JSON_QUOTE_BYTES)) {
          copy.put(TRUNCATED, Boolean.TRUE);
          break;
        }
        copy.put(key, inline(entry.getValue(), root, stack, budget));
        if (budget.exhausted()) {
          copy.put(TRUNCATED, Boolean.TRUE);
          break;
        }
      }
      return copy;
    }
    if (node instanceof List<?> list) {
      if (!budget.tryConsume(1, STRUCTURAL_BYTES)) {
        return truncated();
      }
      List<Object> copy = new ArrayList<>(Math.min(list.size(), MAX_INITIAL_LIST_CAPACITY));
      for (Object item : list) {
        if (budget.exhausted()) {
          copy.add(truncated());
          break;
        }
        copy.add(inline(item, root, stack, budget));
      }
      return copy;
    }
    if (!budget.tryConsume(1, scalarBytes(node))) {
      return truncated();
    }
    return node;
  }

  private static Object inlineRef(
      String refText, Map<?, ?> root, Deque<String> stack, Budget budget) {
    if (stack.contains(refText)) {
      return marker(CIRCULAR, refText);
    }
    if (stack.size() >= MAX_REF_DEPTH || budget.exhausted()) {
      return marker(REF_LIMIT, refText);
    }
    Object target = pointer(root, refText);
    if (target == null) {
      return marker(REF, refText);
    }
    if (!budget.tryConsume(1, jsonBytesUpperBound(refText) + JSON_QUOTE_BYTES)) {
      return marker(REF_LIMIT, refText);
    }
    stack.addLast(refText);
    Object expanded = inline(target, root, stack, budget);
    stack.removeLast();
    // 目标展开把预算吃光时整个引用退回占位符，保证输出有界且保留可回源的引用文本。
    if (budget.exhausted()) {
      return marker(REF_LIMIT, refText);
    }
    return expanded;
  }

  private static Map<String, String> marker(String key, String refText) {
    Map<String, String> marker = new LinkedHashMap<>();
    marker.put(key, refText);
    return marker;
  }

  private static Map<String, Boolean> truncated() {
    Map<String, Boolean> marker = new LinkedHashMap<>();
    marker.put(TRUNCATED, Boolean.TRUE);
    return marker;
  }

  private static int scalarBytes(Object node) {
    if (node == null) {
      return 4;
    }
    if (node instanceof String text) {
      return jsonBytesUpperBound(text);
    }
    return jsonBytesUpperBound(String.valueOf(node));
  }

  /** JSON 字符串序列化字节数的保守上界：转义/控制字符按 6 字节、UTF-8 按字符宽度计。 */
  private static int jsonBytesUpperBound(String value) {
    int bytes = JSON_QUOTE_BYTES;
    for (int index = 0; index < value.length(); index++) {
      char current = value.charAt(index);
      if (current == '"' || current == '\\' || current < ' ') {
        bytes += MAX_ESCAPED_CHAR_BYTES;
      } else if (current <= ASCII_MAX) {
        bytes += 1;
      } else if (current <= TWO_BYTE_UTF8_MAX) {
        bytes += 2;
      } else {
        bytes += 3;
      }
    }
    return bytes;
  }

  /** 单次展开的节点与字节预算；耗尽的引用改写为 {@code $refLimitExceeded} 而不是继续膨胀。 */
  private static final class Budget {

    private int remainingNodes;
    private int remainingBytes;

    private Budget(int remainingNodes, int remainingBytes) {
      this.remainingNodes = remainingNodes;
      this.remainingBytes = remainingBytes;
    }

    private boolean exhausted() {
      return remainingNodes <= 0 || remainingBytes <= 0;
    }

    private boolean tryConsume(int nodes, int bytes) {
      if (remainingNodes < nodes || remainingBytes < bytes) {
        return false;
      }
      remainingNodes -= nodes;
      remainingBytes -= bytes;
      return true;
    }
  }

  private static Object pointer(Object root, String ref) {
    Object current = root;
    for (String raw : ref.substring(LOCAL_PREFIX.length()).split(POINTER_SEPARATOR, -1)) {
      String part = decode(raw);
      if (!(current instanceof Map<?, ?> map) || !map.containsKey(part)) {
        return null;
      }
      current = map.get(part);
    }
    return current;
  }

  private static String decode(String raw) {
    return raw.replace("~1", "/").replace("~0", "~");
  }

  private static int lineCount(String text) {
    int lines = 1;
    for (int index = 0; index < text.length(); index++) {
      if (text.charAt(index) == '\n') {
        lines++;
      }
    }
    return lines;
  }

  private static String asciiLower(String value) {
    StringBuilder out = new StringBuilder(value.length());
    for (int index = 0; index < value.length(); index++) {
      char current = value.charAt(index);
      if (current >= 'A' && current <= 'Z') {
        out.append((char) (current - 'A' + 'a'));
      } else {
        out.append(current);
      }
    }
    return out.toString();
  }

  private static String asciiUpper(String value) {
    StringBuilder out = new StringBuilder(value.length());
    for (int index = 0; index < value.length(); index++) {
      char current = value.charAt(index);
      if (current >= 'a' && current <= 'z') {
        out.append((char) (current - 'a' + 'A'));
      } else {
        out.append(current);
      }
    }
    return out.toString();
  }
}
