package com.qualityos.core.schema;

/**
 * 结构化输出 Schema 定义本身非法（语法错、元 Schema 校验失败、超 64 KiB、外部 {@code $ref}、修复次数越界等）。
 *
 * <p>这是<b>入参</b>错误，不是运行错误：抛出时尚未发起任何模型调用，Web 层映射 400、CLI 映射退出码 2，{@code llm_calls} 增量为 0（FR-001 /
 * SC-002）。消息由本类构造，只含固定的原因句与调用方提供的 Schema 名，绝不回显整段 Schema 原文。
 */
public class InvalidSchemaException extends IllegalArgumentException {

  /** 稳定错误码（Web 信封与 CLI 错误码共用）。 */
  public static final String ERROR_CODE = "INVALID_OUTPUT_SCHEMA";

  public InvalidSchemaException(String message) {
    super(message);
  }

  public InvalidSchemaException(String message, Throwable cause) {
    super(message, cause);
  }
}
