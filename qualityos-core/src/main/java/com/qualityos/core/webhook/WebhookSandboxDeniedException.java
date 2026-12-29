package com.qualityos.core.webhook;

/**
 * 回调地址被沙箱拒绝（PRD-Q05 / FR-004）：受理期映射 403，投递期落 {@code FAILED_SANDBOX}。
 *
 * <p><b>不继承 {@code SandboxViolationException}</b>：那个类在 {@code qualityos-tool}，继承它会立刻违反 {@code core
 * -> tool} 的 ArchUnit 红线。这里用 core 自己的类型，由 {@code qualityos-boot} 的校验器实现把两者接起来。
 *
 * <p>异常文本只带受控的地址摘要，由入口层与投递线程分别按「对外话术 / 落库原因码」处理，绝原样回显整串 URL。
 */
public class WebhookSandboxDeniedException extends RuntimeException {

  /** 落库与日志用的稳定原因码。 */
  public static final String REASON_CODE = "WEBHOOK_URL_DENIED";

  public WebhookSandboxDeniedException(String message) {
    super(message == null || message.isBlank() ? "回调地址不在允许连接范围（域名白名单）" : message);
  }

  public WebhookSandboxDeniedException(String message, Throwable cause) {
    super(message == null || message.isBlank() ? "回调地址不在允许连接范围（域名白名单）" : message, cause);
  }

  /** 稳定原因码（审计 / 投递行 {@code last_error} 用）。 */
  public String reasonCode() {
    return REASON_CODE;
  }
}
