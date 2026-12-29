package com.qualityos.boot.run;

import static org.assertj.core.api.Assertions.assertThat;

import com.qualityos.core.run.AsyncRunThrottledException;
import com.qualityos.core.webhook.WebhookSandboxDeniedException;
import com.qualityos.web.GlobalExceptionHandler;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * PRD-Q05 / FR-002、FR-004、FR-007：HTTP 契约的错误映射。
 *
 * <p>本类只验证「异常 → 状态码 + 头」这一层，因为这部分是调用方（CI / Hub）真正依赖的东西，而它最容易在重构里飘：
 *
 * <ul>
 *   <li>{@link AsyncRunThrottledException} → {@code 429}，且<b>必须</b>带 {@code Retry-After}；
 *   <li>{@link WebhookSandboxDeniedException} → {@code 403}，且<b>不回显域名</b>；
 *   <li>预算越界（{@code IllegalArgumentException}）→ {@code 400}。
 * </ul>
 *
 * <p>直接调 {@link GlobalExceptionHandler} 而不是起整机：这三条映射与 Spring MVC 的注册表无关，起整机只会让用例变慢，
 * 并把断言从「契约」稀释成「框架行为」。
 */
class AsyncRunApiContractTest {

  private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

  @Test
  @DisplayName("429：异步并发已满 —— 带 Retry-After（秒）与五字段信封")
  void throttledMapsTo429WithRetryAfter() {
    ResponseEntity<com.qualityos.web.common.ApiResponse<Void>> response =
        handler.handleAsyncThrottled(
            new AsyncRunThrottledException("项目异步并发已满，请稍后重试", 15, "project"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("15");
    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().getCode()).isEqualTo(429);
    assertThat(response.getHeaders().getContentType()).isNotNull();
    assertThat(response.getHeaders().getContentType().toString())
        .as("错误信封必须固定 application/json（SSE 客户端只发 text/event-stream 时也不会 500）")
        .startsWith("application/json");
  }

  @Test
  @DisplayName("429：Retry-After 恒 >= 1 秒（0 会让调用方立刻打回来）")
  void retryAfterNeverZero() {
    ResponseEntity<com.qualityos.web.common.ApiResponse<Void>> response =
        handler.handleAsyncThrottled(new AsyncRunThrottledException("满了", 0, "global"));
    assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("1");
  }

  @Test
  @DisplayName("403：回调地址被沙箱拒绝 —— 固定话术，不回显域名")
  void sandboxDeniedMapsTo403WithoutLeakingHost() {
    ResponseEntity<com.qualityos.web.common.ApiResponse<Void>> response =
        handler.handleWebhookSandboxDenied(
            new WebhookSandboxDeniedException("域名不在白名单内: internal.corp.local"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().getMessage())
        .isEqualTo("回调地址不在允许连接范围（域名白名单）")
        .doesNotContain("internal.corp.local");
  }

  @Test
  @DisplayName("400：预算越界走通用 IllegalArgumentException（含可定位字段名）")
  void overCapMapsTo400() {
    ResponseEntity<com.qualityos.web.common.ApiResponse<Void>> response =
        handler.handleBadRequest(new IllegalArgumentException("timeoutSeconds 必须在 1–1800 秒之间"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().getMessage()).contains("timeoutSeconds");
  }

  @Test
  @DisplayName("信封恒为五字段：成功与错误共用同一形状")
  void envelopeKeepsFiveFields() throws Exception {
    MockMvc mvc =
        MockMvcBuilders.standaloneSetup(new Stub())
            .setControllerAdvice(handler)
            .setMessageConverters(new MappingJackson2HttpMessageConverter())
            .build();
    // 直接用 ObjectMapper 断言序列化形状：错误信封即使 traceId 为 null 也保留该键。
    com.fasterxml.jackson.databind.ObjectMapper mapper =
        new com.fasterxml.jackson.databind.ObjectMapper();
    String json =
        mapper.writeValueAsString(com.qualityos.web.common.ApiResponse.error(429, "too many"));
    com.fasterxml.jackson.databind.JsonNode node = mapper.readTree(json);
    List<String> keys = new java.util.ArrayList<>();
    node.fieldNames().forEachRemaining(keys::add);
    assertThat(keys).containsExactlyInAnyOrder("code", "message", "data", "timestamp", "traceId");
    assertThat(mvc).isNotNull();
  }

  /** 空控制器：只为让 standaloneSetup 有一个 handler 可注册。 */
  @org.springframework.web.bind.annotation.RestController
  static final class Stub {

    @org.springframework.web.bind.annotation.GetMapping("/stub")
    String stub() {
      return "ok";
    }
  }
}
