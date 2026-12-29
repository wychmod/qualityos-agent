package com.qualityos.core.schema;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 结构化输出的不可变规格（FR-001 / data-model §1）：期望的 JSON Schema、严格模式与有界纠偏次数。
 *
 * <p><b>构造即校验（fail-closed）</b>：名称格式、体积上限、Draft 2020-12 元 Schema 合规、外部 {@code $ref} 阻断、Schema
 * 可编译，全部在构造期完成。任一不合规抛 {@link InvalidSchemaException}（入参错误，Web 400 / CLI 退出码 2），
 * 因此<b>任何持有本实例的代码都可以假定 Schema 可用</b>，运行期不必再重复编译检查。
 *
 * <p>默认值：{@code strict = false}、{@code maxRepairAttempts = 2}；纠偏次数上限 3（超过 3 次属于「用模型调用掩盖设计问题」， 既烧钱又把
 * deadline 拖穿，见 spec Edge Cases）。
 *
 * @param name Schema 名（内置目录名或自定义名），{@code ^[a-zA-Z0-9._-]{1,128}$}
 * @param schemaVersion 语义版本标识，非空，缺省 {@value #DEFAULT_VERSION}
 * @param jsonSchema Draft 2020-12 JSON Schema 文档原文，非空且不超过 {@value
 *     StructuredOutputValidator#MAX_SCHEMA_BYTES} 字节
 * @param strict 严格模式：{@code true} 时拒绝任何 Markdown 围栏包裹的输出
 * @param maxRepairAttempts 有界纠偏轮数，取值 {@code [0, 3]}
 */
public record OutputSchemaSpec(
    String name, String schemaVersion, String jsonSchema, boolean strict, int maxRepairAttempts) {

  /** 纠偏次数默认值。 */
  public static final int DEFAULT_MAX_REPAIR_ATTEMPTS = 2;

  /** 纠偏次数下界：0 表示「只校验一次，不纠偏」。 */
  public static final int MIN_REPAIR_ATTEMPTS = 0;

  /** 纠偏次数上界（超过即拒绝，见类注释）。 */
  public static final int MAX_REPAIR_ATTEMPTS = 3;

  /** Schema 名缺省版本。 */
  public static final String DEFAULT_VERSION = "1";

  /** Schema 名允许的字符集与长度。 */
  private static final int MAX_NAME_LENGTH = 128;

  private static final Pattern NAME_PATTERN =
      Pattern.compile("^[a-zA-Z0-9._-]{1," + MAX_NAME_LENGTH + "}$");

  public OutputSchemaSpec {
    if (name == null || !NAME_PATTERN.matcher(name).matches()) {
      throw new InvalidSchemaException(
          "outputSchema.name 必须是 1.."
              + MAX_NAME_LENGTH
              + " 位的 [a-zA-Z0-9._-]，收到: "
              + boundName(name));
    }
    schemaVersion =
        (schemaVersion == null || schemaVersion.isBlank())
            ? DEFAULT_VERSION
            : schemaVersion.strip();
    if (maxRepairAttempts < MIN_REPAIR_ATTEMPTS || maxRepairAttempts > MAX_REPAIR_ATTEMPTS) {
      throw new InvalidSchemaException(
          "outputSchema.maxRepairAttempts 必须在 "
              + MIN_REPAIR_ATTEMPTS
              + ".."
              + MAX_REPAIR_ATTEMPTS
              + " 之间，收到: "
              + maxRepairAttempts);
    }
    StructuredOutputValidator.shared().verifySchema(name, jsonSchema);
  }

  /** 最常用的三参构造：非严格、默认纠偏 2 次、版本 1。 */
  public OutputSchemaSpec(String name, String jsonSchema) {
    this(name, DEFAULT_VERSION, jsonSchema, false, DEFAULT_MAX_REPAIR_ATTEMPTS);
  }

  /** 四参构造：显式严格模式，剩余取默认。 */
  public OutputSchemaSpec(String name, String jsonSchema, boolean strict) {
    this(name, DEFAULT_VERSION, jsonSchema, strict, DEFAULT_MAX_REPAIR_ATTEMPTS);
  }

  /** 返回替换纠偏次数的副本（用于 CLI / API 显式指定次数）。 */
  public OutputSchemaSpec withMaxRepairAttempts(int attempts) {
    return new OutputSchemaSpec(name, schemaVersion, jsonSchema, strict, attempts);
  }

  /** 返回替换严格模式的副本。 */
  public OutputSchemaSpec withStrict(boolean strictMode) {
    return new OutputSchemaSpec(name, schemaVersion, jsonSchema, strictMode, maxRepairAttempts);
  }

  /** 供日志与事件使用的安全标识（名称已受正则约束，仍按仓库口径做 CRLF 净化）。 */
  public String safeLabel() {
    String label = name + "@" + schemaVersion;
    return label.replaceAll("[\r\n]", "_");
  }

  /** 错误消息里回显名称时先净化再截断：拒绝名称不能把整段超长/换行输入反射进响应体。 */
  private static String boundName(String value) {
    if (value == null) {
      return "null";
    }
    String text = value.replaceAll("[\r\n]", "_");
    if (text.length() > MAX_NAME_LENGTH) {
      return text.substring(0, MAX_NAME_LENGTH) + "…";
    }
    return text;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OutputSchemaSpec spec)) {
      return false;
    }
    return strict == spec.strict
        && maxRepairAttempts == spec.maxRepairAttempts
        && name.equals(spec.name)
        && schemaVersion.equals(spec.schemaVersion)
        && jsonSchema.equals(spec.jsonSchema);
  }

  @Override
  public int hashCode() {
    return Objects.hash(name, schemaVersion, jsonSchema, strict, maxRepairAttempts);
  }
}
