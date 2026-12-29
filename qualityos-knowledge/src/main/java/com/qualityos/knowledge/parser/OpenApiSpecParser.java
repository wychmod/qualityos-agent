package com.qualityos.knowledge.parser;

import com.qualityos.core.knowledge.KnowledgeErrorCode;
import com.qualityos.core.knowledge.KnowledgeException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 按 path + method 切分 OpenAPI，并把本地 {@code $ref} 展开。循环引用写成 {@code $circularRef}。 */
public final class OpenApiSpecParser {

  private static final String REF = "$ref";
  private static final String CIRCULAR = "$circularRef";
  private static final String LOCAL_PREFIX = "#/";
  private static final String POINTER_SEPARATOR = "/";
  private static final int MAX_EXPANSION_NODES = 50_000;
  private static final int MAX_CHUNK_BYTES = 2 * 1024 * 1024;
  private static final Set<String> METHODS =
      Set.of("get", "post", "put", "patch", "delete", "head", "options", "trace");

  public List<QaPreparedChunk> parse(String content) {
    Object loaded = BoundedYaml.load(content);
    if (!(loaded instanceof Map<?, ?> spec)) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "OpenAPI 根节点必须是映射");
    }
    Object paths = spec.get("paths");
    if (!(paths instanceof Map<?, ?> pathMap) || pathMap.isEmpty()) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "OpenAPI 缺少 paths");
    }
    Map<String, CachedExpansion> refCache = new HashMap<>(Math.max(1, pathMap.size() * 2));
    List<QaPreparedChunk> chunks = new ArrayList<>();
    for (Map.Entry<?, ?> pathEntry : pathMap.entrySet()) {
      appendPath(chunks, spec, String.valueOf(pathEntry.getKey()), pathEntry.getValue(), refCache);
    }
    if (chunks.isEmpty()) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "OpenAPI 没有可索引的操作");
    }
    return List.copyOf(chunks);
  }

  private static void appendPath(
      List<QaPreparedChunk> chunks,
      Map<?, ?> spec,
      String apiPath,
      Object operations,
      Map<String, CachedExpansion> refCache) {
    if (!(operations instanceof Map<?, ?> methods)) {
      return;
    }
    for (Map.Entry<?, ?> entry : methods.entrySet()) {
      String method = asciiLower(String.valueOf(entry.getKey()));
      if (!METHODS.contains(method) || !(entry.getValue() instanceof Map<?, ?> operation)) {
        continue;
      }
      chunks.add(operationChunk(spec, apiPath, method, operation, refCache));
    }
  }

  private static QaPreparedChunk operationChunk(
      Map<?, ?> spec,
      String apiPath,
      String method,
      Map<?, ?> operation,
      Map<String, CachedExpansion> refCache) {
    ExpansionState state = new ExpansionState(refCache);
    Deque<String> stack = new ArrayDeque<>();
    Object expanded = inline(operation, spec, state, stack);
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("apiPath", apiPath);
    body.put("httpMethod", asciiUpper(method));
    body.put("operation", expanded);
    String json = BoundedYaml.write(body);
    if (json.getBytes(StandardCharsets.UTF_8).length > MAX_CHUNK_BYTES) {
      throw new KnowledgeException(
          KnowledgeErrorCode.DOCUMENT_TOO_LARGE, "OpenAPI 单接口展开超过 2 MiB 上限");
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

  private static Object inline(
      Object node, Map<?, ?> root, ExpansionState state, Deque<String> stack) {
    state.consumeNode();
    if (node instanceof Map<?, ?> map) {
      Object ref = map.get(REF);
      if (ref instanceof String refText && refText.startsWith(LOCAL_PREFIX)) {
        return inlineRef(refText, root, state, stack);
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      for (Map.Entry<?, ?> entry : map.entrySet()) {
        copy.put(String.valueOf(entry.getKey()), inline(entry.getValue(), root, state, stack));
      }
      return copy;
    }
    if (node instanceof List<?> list) {
      List<Object> copy = new ArrayList<>(list.size());
      for (Object item : list) {
        copy.add(inline(item, root, state, stack));
      }
      return copy;
    }
    return node;
  }

  private static Object inlineRef(
      String refText, Map<?, ?> root, ExpansionState state, Deque<String> stack) {
    if (stack.contains(refText)) {
      state.cycleObserved = true;
      return marker(CIRCULAR, refText);
    }
    CachedExpansion cached = state.cache.get(refText);
    if (cached != null) {
      state.consumeNodes(cached.nodes());
      return cached.value();
    }
    Object target = pointer(root, refText);
    if (target == null) {
      return marker(REF, refText);
    }
    boolean outerCycle = state.cycleObserved;
    state.cycleObserved = false;
    int before = state.nodes;
    stack.addLast(refText);
    Object expanded = inline(target, root, state, stack);
    stack.removeLast();
    boolean innerCycle = state.cycleObserved;
    state.cycleObserved = outerCycle || innerCycle;
    if (!innerCycle) {
      state.cache.put(refText, new CachedExpansion(expanded, state.nodes - before));
    }
    return expanded;
  }

  private static Map<String, String> marker(String key, String value) {
    Map<String, String> marker = new LinkedHashMap<>();
    marker.put(key, value);
    return marker;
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

  private record CachedExpansion(Object value, int nodes) {}

  private static final class ExpansionState {
    private final Map<String, CachedExpansion> cache;
    private int nodes;
    private boolean cycleObserved;

    private ExpansionState(Map<String, CachedExpansion> cache) {
      this.cache = cache;
    }

    private void consumeNode() {
      consumeNodes(1);
    }

    private void consumeNodes(int count) {
      nodes += count;
      if (nodes > MAX_EXPANSION_NODES) {
        throw new KnowledgeException(
            KnowledgeErrorCode.DOCUMENT_TOO_LARGE, "OpenAPI $ref 展开超过节点上限");
      }
    }
  }
}
