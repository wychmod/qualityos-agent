package com.qualityos.knowledge.parser;

import com.qualityos.core.knowledge.KnowledgeErrorCode;
import com.qualityos.core.knowledge.KnowledgeException;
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
  private static final String LOCAL_PREFIX = "#/";
  private static final String POINTER_SEPARATOR = "/";
  private static final Set<String> METHODS =
      Set.of("get", "post", "put", "patch", "delete", "head", "options", "trace");

  /**
   * 单个操作展开后的结构节点上限。分层 {@code $ref} 合流（{@code A -> {B, B}}、{@code B -> {C, C}}）会指数放大： 3 KB 输入可以展开成几十
   * MB，不设上限就是一条 OOM / 本地拒绝服务路径。
   */
  private static final int MAX_EXPANDED_NODES = 20_000;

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
    Deque<String> ancestors = new ArrayDeque<>();
    Budget budget = new Budget(MAX_EXPANDED_NODES);
    Object expanded = inline(operation, spec, stack, ancestors, budget);
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("apiPath", apiPath);
    body.put("httpMethod", asciiUpper(method));
    body.put("operation", expanded);
    String json = BoundedYaml.write(body);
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

  private static Object inline(
      Object node, Map<?, ?> root, Deque<String> stack, Deque<String> ancestors, Budget budget) {
    if (node instanceof Map<?, ?> map) {
      Object ref = map.get(REF);
      if (ref instanceof String refText && refText.startsWith(LOCAL_PREFIX)) {
        return inlineRef(refText, root, stack, ancestors, budget);
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      for (Map.Entry<?, ?> entry : map.entrySet()) {
        copy.put(
            String.valueOf(entry.getKey()),
            inline(entry.getValue(), root, stack, ancestors, budget));
      }
      return copy;
    }
    if (node instanceof List<?> list) {
      List<Object> copy = new ArrayList<>(list.size());
      for (Object item : list) {
        copy.add(inline(item, root, stack, ancestors, budget));
      }
      return copy;
    }
    return node;
  }

  private static Object inlineRef(
      String refText, Map<?, ?> root, Deque<String> stack, Deque<String> ancestors, Budget budget) {
    if (stack.contains(refText)) {
      return marker(CIRCULAR, refText);
    }
    Object target = pointer(root, refText);
    if (target == null) {
      return marker(REF, refText);
    }
    // 同一条展开路径上已经展开过的引用不再复制一遍：共享 $ref 的指数膨胀由此变成线性。
    // 仍保留原始引用文本，调用方（人和模型）能顺着它回源文档取完整定义。
    if (ancestors.contains(refText) || !budget.consume()) {
      return marker(REF_LIMIT, refText);
    }
    stack.addLast(refText);
    ancestors.addLast(refText);
    Object expanded = inline(target, root, stack, ancestors, budget);
    ancestors.removeLast();
    stack.removeLast();
    return expanded;
  }

  private static Map<String, String> marker(String key, String refText) {
    Map<String, String> marker = new LinkedHashMap<>();
    marker.put(key, refText);
    return marker;
  }

  /** 单次展开的节点预算；耗尽的引用改写为 {@code $refLimitExceeded} 而不是继续膨胀。 */
  private static final class Budget {

    private int remaining;

    private Budget(int remaining) {
      this.remaining = remaining;
    }

    private boolean consume() {
      remaining--;
      return remaining >= 0;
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
