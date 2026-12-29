package com.qualityos.core.schema;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/**
 * 一次结构化输出校验的结果（data-model §1）。
 *
 * <p>不变量：{@code valid == true} 时 {@code parsedJson} 非空且 {@code errors} 为空；{@code valid == false} 时
 * {@code parsedJson} 为 null 且 {@code errors} 至少一条。每条错误格式化为 {@code <jsonPath>: <message>}，路径已按
 * {@code $} 根归一（例：{@code $.category: 未找到所需属性}）。
 *
 * @param valid 是否通过完整 Schema 校验
 * @param parsedJson 通过时为解析后的 Jackson 2 节点；未通过为 null
 * @param errors 精确字段路径 + 原因（不可变、有序、非空当且仅当未通过）
 * @param strippedFence 是否剥离过一层外层 {@code ```json} 围栏（只用于诊断，不改变结论）
 */
public record StructuredOutputValidationResult(
    boolean valid, JsonNode parsedJson, List<String> errors, boolean strippedFence) {

  public StructuredOutputValidationResult {
    errors = errors == null ? List.of() : List.copyOf(errors);
    if (valid) {
      requirePassInvariant(parsedJson, errors);
    } else {
      requireFailInvariant(parsedJson, errors);
    }
  }

  /** 通过态不变量：必须有解析结果，且不得携带错误。 */
  private static void requirePassInvariant(JsonNode parsedJson, List<String> errors) {
    if (parsedJson != null && errors.isEmpty()) {
      return;
    }
    throw new IllegalArgumentException("valid=true 时必须有解析结果且错误清单为空");
  }

  /** 未通过态不变量：不得带解析结果，且至少一条错误。 */
  private static void requireFailInvariant(JsonNode parsedJson, List<String> errors) {
    if (parsedJson == null && !errors.isEmpty()) {
      return;
    }
    throw new IllegalArgumentException("valid=false 时不得带解析结果，且必须至少一条错误");
  }

  /** 通过校验的结果。 */
  public static StructuredOutputValidationResult pass(JsonNode parsedJson, boolean strippedFence) {
    return new StructuredOutputValidationResult(true, parsedJson, List.of(), strippedFence);
  }

  /** 未通过校验的结果。 */
  public static StructuredOutputValidationResult fail(List<String> errors, boolean strippedFence) {
    return new StructuredOutputValidationResult(false, null, errors, strippedFence);
  }
}
