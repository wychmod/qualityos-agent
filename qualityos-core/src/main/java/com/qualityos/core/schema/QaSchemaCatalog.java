package com.qualityos.core.schema;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 内置版本化测开 Schema 目录（FR-002）：按名字解析 {@code qa.*.v1} 四套标准 Schema，也接受调用方内联自定义 Schema。
 *
 * <p>四套内置 Schema 以 classpath 资源形式随 {@code qualityos-core} 发布（{@code /schemas/qa/*.schema.json}），
 * 单一事实源是那些文件，本类不复制它们的字段清单——复制一份必然与文件漂移（细节见 {@code data-model.md} 与 {@code QaSchemaCatalogTest}
 * 的正负样本用例）。
 *
 * <p><b>解析顺序</b>（{@link #resolve}）：显式内联 {@code jsonSchema} 优先 → 内置名 → 都没有则 {@link
 * InvalidSchemaException}。内联 Schema 也走 {@link OutputSchemaSpec} 构造期的同一套强校验（体积、方言、外部 {@code $ref}、 元
 * Schema），因此「未知内置名但带了合法内联 Schema」是允许的自定义路径。
 *
 * <p><b>未知名的失败必须快</b>：解析发生在受理阶段（任何模型调用之前），所以未知名 + 无内联 Schema 时 {@code llm_calls} 增量为
 * 0（SC-002）。异常文本点名收到的名字，但受 128 字符上限保护，不会把超长输入反射回响应体。
 *
 * <p>线程安全：内置内容在构造期一次性读入不可变 Map；每次 {@link #resolve} 都新建 {@link OutputSchemaSpec}（构造期会再校验一次，
 * 成本是一次内存编译，已在 {@code 3.0.0} 的缓存里命中）。
 */
public final class QaSchemaCatalog {

  /** 内置 Schema 名（解析顺序与声明顺序一致，供测试与错误消息列举）。 */
  public static final List<String> BUILT_IN_NAMES =
      List.of(
          "qa.test_plan.v1",
          "qa.test_cases.v1",
          "qa.failure_triage.v1",
          "qa.quality_gate.v1",
          "eval.judge_score.v1");

  /** 调用方未指定 Schema 版本时使用。 */
  public static final String DEFAULT_SCHEMA_VERSION = "v1";

  /** 名字后缀与版本号的约定分隔符。 */
  private static final String VERSION_SEPARATOR = ".v";

  /** Jackson 2 读到的内联 Schema 副本缓存已由 {@link OutputSchemaSpec} 的元 Schema 校验覆盖，这里只缓存原文。 */
  private final Map<String, String> builtIn;

  private static final class DefaultHolder {
    private static final QaSchemaCatalog INSTANCE = new QaSchemaCatalog();
  }

  /** 共享的默认实例（内置内容只读，可跨线程共用）。 */
  public static QaSchemaCatalog shared() {
    return DefaultHolder.INSTANCE;
  }

  public QaSchemaCatalog() {
    this.builtIn = loadBuiltIns();
  }

  /**
   * 解析一份 Schema 规格。
   *
   * @param name Schema 名（内置名或自定义名）
   * @param inlineJsonSchema 内联 Schema 原文；非空时优先于内置目录
   * @param strict 严格模式（拒绝 Markdown 围栏）
   * @param maxRepairAttempts 有界纠偏次数 {@code [0, 3]}
   * @return 已通过全部强校验的规格
   * @throws InvalidSchemaException 未知内置名且无内联 Schema，或内联 Schema 非法
   */
  public OutputSchemaSpec resolve(
      String name, String inlineJsonSchema, boolean strict, int maxRepairAttempts) {
    String resolvedName = (name == null || name.isBlank()) ? null : name.strip();
    String schema =
        (inlineJsonSchema == null || inlineJsonSchema.isBlank()) ? null : inlineJsonSchema;
    if (schema == null) {
      if (resolvedName == null) {
        throw new InvalidSchemaException("outputSchema.name 不能为空");
      }
      schema = builtIn.get(resolvedName);
      if (schema == null) {
        throw new InvalidSchemaException(
            "未知的内置 Schema 名: "
                + clamp(resolvedName)
                + "（可选: "
                + String.join(", ", BUILT_IN_NAMES)
                + "；自定义 Schema 请在请求里内联 jsonSchema）");
      }
    }
    String version = versionOf(resolvedName);
    return new OutputSchemaSpec(
        resolvedName == null ? "custom" : resolvedName, version, schema, strict, maxRepairAttempts);
  }

  /** 两参简化解析：非严格、默认纠偏 2 次。 */
  public OutputSchemaSpec resolve(String name) {
    return resolve(name, null, false, OutputSchemaSpec.DEFAULT_MAX_REPAIR_ATTEMPTS);
  }

  /** 是否内置名（大小写敏感，与 {@link #resolve} 的查表口径一致）。 */
  public boolean isBuiltIn(String name) {
    return name != null && builtIn.containsKey(name.strip());
  }

  /** 内置 Schema 原文（测试与诊断用）；未知名返回 null。 */
  public String builtInSchema(String name) {
    return name == null ? null : builtIn.get(name.strip());
  }

  /** 内置名清单（不可变）。 */
  public List<String> names() {
    return BUILT_IN_NAMES;
  }

  /**
   * 名字中的版本后缀：{@code qa.quality_gate.v1} → {@code v1}；自定义无版本后缀时取 {@link #DEFAULT_SCHEMA_VERSION}。
   */
  private static String versionOf(String name) {
    if (name == null) {
      return DEFAULT_SCHEMA_VERSION;
    }
    int index = name.lastIndexOf(VERSION_SEPARATOR);
    if (index < 0 || index + VERSION_SEPARATOR.length() >= name.length()) {
      return DEFAULT_SCHEMA_VERSION;
    }
    return name.substring(index + VERSION_SEPARATOR.length() - 1);
  }

  /** 从 classpath 读入四套内置 Schema；任一缺失或不可读都视为构建期缺陷，直接启动失败（fail-closed）。 */
  private static Map<String, String> loadBuiltIns() {
    Map<String, String> loaded = new LinkedHashMap<>();
    for (String name : BUILT_IN_NAMES) {
      String resource = StructuredOutputValidator.classpathLayout().get(name);
      String text = readResource(resource);
      if (text == null || text.isBlank()) {
        throw new IllegalStateException("内置 QA Schema 缺失或为空: " + resource);
      }
      loaded.put(name, text);
    }
    return Map.copyOf(loaded);
  }

  /** 读 classpath 资源为 UTF-8 文本；资源不存在返回 null（由调用方决定是致命还是可空）。 */
  private static String readResource(String resource) {
    try (InputStream stream = QaSchemaCatalog.class.getResourceAsStream(resource)) {
      if (stream == null) {
        return null;
      }
      return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException failure) {
      throw new IllegalStateException("内置 QA Schema 读取失败: " + resource, failure);
    }
  }

  /** 错误消息里的名字长度上限：防止超长输入进入响应体与日志。 */
  private static String clamp(String name) {
    String text = name.replaceAll("[\r\n]", "_");
    return text.length() > 128 ? text.substring(0, 128) + "…" : text;
  }
}
