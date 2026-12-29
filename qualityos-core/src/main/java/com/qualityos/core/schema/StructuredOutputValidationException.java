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

  /** 异常文本里附带的最大错误条数与总字符数：让 CLI/终态 errorMessage 能定位字段，又不撑爆响应。 */
  private static final int MESSAGE_MAX_ERRORS = 3;

  private static final int MESSAGE_MAX_CHARS = 240;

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
    String summary = "模型输出未通过 JSON Schema 校验（" + count + " 项），且纠偏次数已用尽";
    String detail = briefErrors(errors);
    return detail.isEmpty() ? summary : summary + "：" + detail;
  }

  /** 以前若干条已净化的字段路径作为可读明细；不含模型原文。 */
  private static String briefErrors(List<String> errors) {
    StringBuilder detail = new StringBuilder();
    int added = 0;
    for (String error : errors) {
      if (added >= MESSAGE_MAX_ERRORS) {
        break;
      }
      String clean = error == null ? "" : error.replaceAll("[\r\n]", "_").strip();
      if (clean.isEmpty()) {
        continue;
      }
      if (detail.length() > 0) {
        detail.append("；");
      }
      detail.append(clean);
      added++;
    }
    if (detail.length() > MESSAGE_MAX_CHARS) {
      detail.setLength(MESSAGE_MAX_CHARS);
      detail.append("…");
    }
    return detail.toString();
  }
}
