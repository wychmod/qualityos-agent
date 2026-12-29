package com.qualityos.knowledge.parser;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.knowledge.KnowledgeErrorCode;
import com.qualityos.core.knowledge.KnowledgeException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

/** YAML / JSON 载荷上限与安全构造。拒绝别名炸弹、过深嵌套和超过 5 MiB 的正文。 */
public final class BoundedYaml {

  public static final int MAX_PAYLOAD_BYTES = 5 * 1024 * 1024;
  private static final int MAX_ALIASES = 50;
  private static final int MAX_DEPTH = 64;
  private static final String JSON_OBJECT = "{";
  private static final String JSON_ARRAY = "[";
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

  private BoundedYaml() {}

  static Object load(String content) {
    byte[] bytes = content == null ? new byte[0] : content.getBytes(StandardCharsets.UTF_8);
    if (bytes.length > MAX_PAYLOAD_BYTES) {
      throw new KnowledgeException(KnowledgeErrorCode.DOCUMENT_TOO_LARGE, "文档超过 5 MiB 上限");
    }
    String trimmed = content == null ? "" : content.stripLeading();
    if (trimmed.startsWith(JSON_OBJECT) || trimmed.startsWith(JSON_ARRAY)) {
      return readJson(content);
    }
    return readYaml(content);
  }

  public static String write(Map<String, Object> values) {
    try {
      return MAPPER.writeValueAsString(values);
    } catch (JsonProcessingException failure) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "元数据无法序列化", false, failure);
    }
  }

  private static Object readJson(String content) {
    try {
      return MAPPER.readValue(content, Object.class);
    } catch (JsonProcessingException failure) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "JSON 解析失败", false, failure);
    }
  }

  private static Object readYaml(String content) {
    LoaderOptions options = new LoaderOptions();
    options.setAllowDuplicateKeys(false);
    options.setAllowRecursiveKeys(false);
    options.setMaxAliasesForCollections(MAX_ALIASES);
    options.setNestingDepthLimit(MAX_DEPTH);
    options.setCodePointLimit(MAX_PAYLOAD_BYTES);
    try {
      return new Yaml(new SafeConstructor(options)).load(content);
    } catch (YAMLException failure) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "YAML 解析失败", false, failure);
    }
  }

  public static Map<String, Object> readObject(String json) {
    try {
      return MAPPER.readValue(json, MAP_TYPE);
    } catch (JsonProcessingException failure) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "元数据无法读取", false, failure);
    }
  }
}
