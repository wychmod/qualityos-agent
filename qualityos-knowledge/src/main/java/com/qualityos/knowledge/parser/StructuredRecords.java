package com.qualityos.knowledge.parser;

import com.qualityos.core.knowledge.KnowledgeErrorCode;
import com.qualityos.core.knowledge.KnowledgeException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 把 YAML / JSON 正文收成一串记录。根是列表，或映射里的指定列表，或单条映射。 */
final class StructuredRecords {

  private StructuredRecords() {}

  static List<Map<String, Object>> read(String content, List<String> nestedKeys) {
    Object loaded = BoundedYaml.load(content);
    if (loaded instanceof List<?> list) {
      return maps(list);
    }
    if (loaded instanceof Map<?, ?> map) {
      Object nested = nestedList(map, nestedKeys);
      if (nested instanceof List<?> list) {
        return maps(list);
      }
      return List.of(stringKeyMap(map));
    }
    throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "文档根节点必须是列表或映射");
  }

  private static Object nestedList(Map<?, ?> map, List<String> nestedKeys) {
    if (nestedKeys == null) {
      return null;
    }
    for (String key : nestedKeys) {
      Object value = map.get(key);
      if (value instanceof List<?>) {
        return value;
      }
    }
    return null;
  }

  private static List<Map<String, Object>> maps(List<?> list) {
    if (list.isEmpty()) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "记录列表不能为空");
    }
    List<Map<String, Object>> records = new ArrayList<>(list.size());
    for (Object item : list) {
      if (!(item instanceof Map<?, ?> map)) {
        throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "每条记录必须是映射");
      }
      records.add(stringKeyMap(map));
    }
    return List.copyOf(records);
  }

  private static Map<String, Object> stringKeyMap(Map<?, ?> map) {
    Map<String, Object> copy = new LinkedHashMap<>();
    for (Map.Entry<?, ?> entry : map.entrySet()) {
      copy.put(String.valueOf(entry.getKey()), entry.getValue());
    }
    return copy;
  }
}
