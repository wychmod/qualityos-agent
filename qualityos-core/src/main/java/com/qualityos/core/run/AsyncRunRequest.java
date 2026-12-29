package com.qualityos.core.run;

import java.util.Map;

/**
 * 异步运行受理参数（PRD-Q05 / FR-002）。
 *
 * <p>与同步入口的差别只在「多带了什么」：轮数与超时预算、回调目标、外部引用、幂等键与结构化输出声明。会话、Agent、主体与作用域
 * 由入口层从请求与令牌里取，<b>不</b>进本记录——它们不是调用方可自由声明的字段。
 *
 * <p><b>幂等键必须非空</b>：异步语义下调用方拿不到响应只需重试，缺键会让每次重试都变成一条新运行，回调也会重复投递。 因此这里构造即校验（空白直接 400），不做「缺省生成一个」的兜底。
 *
 * @param idempotencyKey 幂等键（1–128 位 ASCII，由入口层按正则预校验）
 * @param requestHash 请求体规范化后的 SHA-256（同键不同摘要 → 409）
 * @param profileName Agent 名
 * @param message 用户消息
 * @param timeoutSeconds 申请的异步超时（秒）；{@code null} 沿用默认
 * @param maxIterations 申请的轮数上限；{@code null} 沿用 Profile 默认
 * @param callbackUrl 终态回调地址；{@code null} 表示不回调
 * @param callbackHeaders 随回调发送的 {@code X-Callback-*} 头（已通过白名单校验）
 * @param externalRef 外部引用（MR / build / job 号），原样回显进回调载荷
 * @param outputSchema 结构化输出声明（soft 集成 Q03）；{@code null} 表示自由文本
 */
public record AsyncRunRequest(
    String idempotencyKey,
    String requestHash,
    String profileName,
    String message,
    Integer timeoutSeconds,
    Integer maxIterations,
    String callbackUrl,
    Map<String, String> callbackHeaders,
    String externalRef,
    com.qualityos.core.schema.OutputSchemaSpec outputSchema) {

  /** 幂等键与请求摘要的长度上限（与 034 的清理幂等键同口径）。 */
  public static final int MAX_IDEMPOTENCY_KEY_LENGTH = 128;

  /** 回调头数量上限（契约 §1）。 */
  public static final int MAX_CALLBACK_HEADERS = 8;

  /** 单个回调头的值长度上限（契约 §1）。 */
  public static final int MAX_CALLBACK_HEADER_VALUE_LENGTH = 256;

  public AsyncRunRequest {
    if (idempotencyKey == null || idempotencyKey.isBlank()) {
      throw new IllegalArgumentException("缺少 Idempotency-Key 请求头");
    }
    if (idempotencyKey.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
      throw new IllegalArgumentException(
          "Idempotency-Key 不能超过 " + MAX_IDEMPOTENCY_KEY_LENGTH + " 个字符");
    }
    for (int i = 0; i < idempotencyKey.length(); i++) {
      char ch = idempotencyKey.charAt(i);
      if (ch < 0x21 || ch > 0x7E) {
        throw new IllegalArgumentException("Idempotency-Key 必须是 1–128 位 ASCII 字符");
      }
    }
    if (profileName == null || profileName.isBlank()) {
      throw new IllegalArgumentException("profile 不能为空");
    }
    if (callbackHeaders == null || callbackHeaders.isEmpty()) {
      callbackHeaders = Map.of();
    } else {
      for (Map.Entry<String, String> entry : callbackHeaders.entrySet()) {
        if (entry.getKey() == null || entry.getValue() == null) {
          throw new IllegalArgumentException("callbackHeaders 不能包含 null");
        }
      }
      callbackHeaders = Map.copyOf(new java.util.TreeMap<>(callbackHeaders));
    }
    if (callbackHeaders.size() > MAX_CALLBACK_HEADERS) {
      throw new IllegalArgumentException("callbackHeaders 最多 " + MAX_CALLBACK_HEADERS + " 项");
    }
  }

  /** 是否要求终态回调。 */
  public boolean hasCallback() {
    return callbackUrl != null && !callbackUrl.isBlank();
  }
}
