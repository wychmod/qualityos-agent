package com.qualityos.core.webhook;

/**
 * 回调地址的沙箱校验口（PRD-Q05 / FR-004）。
 *
 * <p><b>为什么是 core 里的 SPI 而不是直接调沙箱</b>：真正的实现是 {@code Sandbox.enforce(HTTP_REQUEST)}，而 {@code
 * Sandbox} 在 {@code qualityos-tool}；{@code WebhookDispatcher} 在 {@code qualityos-core}。直接在 core 里
 * import {@code com.qualityos.tool.sandbox.Sandbox} 会触发 ArchUnit 的 {@code core -> tool} 红线。因此这里只留一个
 * {@code String -> void} 的窄口，由 {@code qualityos-boot} 装配成「过沙箱」的实现。
 *
 * <p>两种拒绝语义刻意不合并：
 *
 * <ul>
 *   <li>沙箱拒绝（域名不在白名单）→ {@link WebhookSandboxDeniedException}（受理期 403，投递期 {@code FAILED_SANDBOX}）；
 *   <li>地址本身非法（缺 scheme / 主机名、语法错）→ {@link IllegalArgumentException}（映射 400，是调用方的输入错误）。
 * </ul>
 */
@FunctionalInterface
public interface WebhookUrlValidator {

  /**
   * 校验一个回调地址；不合规则抛异常。
   *
   * @param url 待校验地址（非空）
   * @throws WebhookSandboxDeniedException 沙箱白名单拒绝（403 / {@code FAILED_SANDBOX}）
   * @throws IllegalArgumentException 地址语法非法（400）
   */
  void validate(String url);
}
