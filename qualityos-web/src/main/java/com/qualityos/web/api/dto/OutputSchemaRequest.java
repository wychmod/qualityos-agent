package com.qualityos.web.api.dto;

import com.qualityos.core.schema.InvalidSchemaException;
import com.qualityos.core.schema.OutputSchemaSpec;
import com.qualityos.core.schema.QaSchemaCatalog;

/**
 * REST 请求里的结构化输出声明（068）。
 *
 * <p>只承载调用方给出的原始字段：解析与强校验统一交给 {@link QaSchemaCatalog#resolve}，因此「未知内置名 / 语法错 / 外部 {@code $ref} / 超
 * 64 KiB / 方言不符」全部在受理阶段抛 {@link InvalidSchemaException}（Web 400，零模型调用）， 与 CLI {@code --schema}
 * 走的是同一条校验路径。
 *
 * @param name 内置 Schema 名或自定义名
 * @param jsonSchema 自定义 Schema 原文；非空时优先于内置目录
 * @param strict 严格模式（拒绝 Markdown 围栏）；{@code null} 取默认 false
 * @param maxRepairAttempts 有界纠偏次数 {@code [0, 3]}；{@code null} 取默认 2
 */
public record OutputSchemaRequest(
    String name, String jsonSchema, Boolean strict, Integer maxRepairAttempts) {

  /**
   * 解析为可执行的规格。
   *
   * @return 已通过全部强校验的规格
   * @throws InvalidSchemaException 声明非法（映射 400）
   */
  public OutputSchemaSpec toSpec() {
    return QaSchemaCatalog.shared()
        .resolve(
            name,
            jsonSchema,
            Boolean.TRUE.equals(strict),
            maxRepairAttempts == null
                ? OutputSchemaSpec.DEFAULT_MAX_REPAIR_ATTEMPTS
                : maxRepairAttempts);
  }

  /**
   * 宽松解析：请求未带该段时返回 {@code null}（保持自由文本），带了才校验。
   *
   * @param request 请求里的声明（可空）
   * @return 规格或 {@code null}
   * @throws InvalidSchemaException 声明非法
   */
  public static OutputSchemaSpec resolve(OutputSchemaRequest request) {
    return request == null ? null : request.toSpec();
  }
}
