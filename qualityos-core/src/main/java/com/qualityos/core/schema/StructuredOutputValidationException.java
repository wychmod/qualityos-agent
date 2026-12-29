package com.qualityos.core.schema;

import java.util.List;

/**
 * 模型在纠偏上限内始终没有产出符合 Schema 的 JSON（FR-004）。
 *
 * <p><b>不进入 {@link com.qualityos.core.run.RunStopReason}</b>：该枚举只服务 {@code COMPLETED} 停止原因（035
 * FR-003）。本异常由 {@code RunCoordinator.reasonOf(Throwable)} 映射为 {@code RunStatus.FAILED} + {@code
 * terminalReason = STRUCTURED_OUTPUT_INVALID}，绝不允许以 {@code COMPLETED} 蒙混过关。
 *
 * <p>携带最后一次校验失败的字段路径清单（已 CRLF 净化、条数与长度有界），供 CLI / REST 的 {@code errorDetail}
 * 与审计回查；<b>不含</b>模型原文，避免把坏 JSON 透给上游系统。
 */
public class StructuredOutputValidationException extends RuntimeException {

  /** 写入 {@code runs.terminal_reason} 与对外错误码的稳定字符串。 */
  public static final String ERROR_CODE = "STRUCTURED_OUTPUT_INVALID";

  private final List<String> validationErrors;

  public StructuredOutputValidationException(List<String> validationErrors) {
    super(messageOf(validationErrors));
    this.validationErrors = List.copyOf(validationErrors == null ? List.of() : validationErrors);
  }

  /** 最后一次校验失败的字段路径清单（不可变，可能为空）。 */
  public List<String> validationErrors() {
    return validationErrors;
  }

  private static String messageOf(List<String> errors) {
    int count = errors == null ? 0 : errors.size();
    if (count == 0) {
      return "模型输出未通过 JSON Schema 校验，且纠偏次数已用尽";
    }
    return "模型输出未通过 JSON Schema 校验（" + count + " 项），且纠偏次数已用尽";
  }
}
