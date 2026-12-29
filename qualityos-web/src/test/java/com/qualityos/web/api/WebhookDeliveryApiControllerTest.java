package com.qualityos.web.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.qualityos.core.security.DefaultAccessAuthorizer;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.security.PrincipalType;
import com.qualityos.core.webhook.WebhookDelivery;
import com.qualityos.core.webhook.WebhookDeliveryStatus;
import com.qualityos.core.webhook.WebhookDeliveryStore;
import com.qualityos.web.GlobalExceptionHandler;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** PRD-Q05：{@code /api/v1/webhooks/deliveries} 的 HTTP 契约回归。 */
class WebhookDeliveryApiControllerTest {

  private static final Instant NOW = Instant.parse("2026-12-29T10:00:00Z");
  private static final Principal ALICE =
      new Principal(
          "alice", PrincipalType.USER, Set.of("USER"), Set.of(), Set.of("*"), Set.of("*"));

  private WebhookDeliveryStore deliveryStore;
  private MockMvc mvc;
  private PrincipalContext.Scope principalScope;

  @BeforeEach
  void setUp() {
    deliveryStore = mock(WebhookDeliveryStore.class);
    WebhookDeliveryApiController controller =
        new WebhookDeliveryApiController(
            deliveryStore,
            null,
            null,
            new DefaultAccessAuthorizer(false),
            false,
            Clock.fixed(NOW, ZoneOffset.UTC));
    mvc =
        MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    principalScope = PrincipalContext.open(ALICE);
  }

  @AfterEach
  void tearDown() {
    if (principalScope != null) {
      principalScope.close();
    }
    PrincipalContext.clear();
  }

  @Test
  @DisplayName("GET 列表：按当前作用域查询并投影为视图")
  void listReturnsScopedDeliveries() throws Exception {
    when(deliveryStore.list(isNull(), isNull(), eq("default"), eq("local"), eq(100)))
        .thenReturn(List.of(delivery("whd_1", WebhookDeliveryStatus.DEAD_LETTER)));

    mvc.perform(get("/api/v1/webhooks/deliveries"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data[0].deliveryId").value("whd_1"))
        .andExpect(jsonPath("$.data[0].status").value("DEAD_LETTER"))
        .andExpect(jsonPath("$.data[0].headerNames[0]").value("X-Callback-Source"));
  }

  @Test
  @DisplayName("POST 重放：使用注入 Clock 的时间戳（不依赖 Instant.now）")
  void replayUsesInjectedClock() throws Exception {
    WebhookDelivery dead = delivery("whd_dead", WebhookDeliveryStatus.DEAD_LETTER);
    WebhookDelivery pending = delivery("whd_dead", WebhookDeliveryStatus.PENDING);
    when(deliveryStore.find("whd_dead")).thenReturn(Optional.of(dead), Optional.of(pending));
    when(deliveryStore.replay("whd_dead", NOW)).thenReturn(true);

    mvc.perform(post("/api/v1/webhooks/deliveries/{id}/replay", "whd_dead"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.status").value("PENDING"));

    verify(deliveryStore).replay("whd_dead", NOW);
  }

  @Test
  @DisplayName("不可重放状态返回 409，且不调用 replay")
  void nonReplayableStatusReturns409() throws Exception {
    when(deliveryStore.find("whd_done"))
        .thenReturn(Optional.of(delivery("whd_done", WebhookDeliveryStatus.DELIVERED)));

    mvc.perform(post("/api/v1/webhooks/deliveries/{id}/replay", "whd_done"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value(409));

    verify(deliveryStore, never()).replay(eq("whd_done"), any());
  }

  @Test
  @DisplayName("未知状态过滤返回 400")
  void unknownStatusFilterReturns400() throws Exception {
    mvc.perform(get("/api/v1/webhooks/deliveries").param("status", "BOGUS"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(400));
  }

  @Test
  @DisplayName("limit 越界返回 400")
  void outOfRangeLimitReturns400() throws Exception {
    mvc.perform(get("/api/v1/webhooks/deliveries").param("limit", "101"))
        .andExpect(status().isBadRequest());
    verify(deliveryStore, never()).list(any(), any(), any(), any(), anyInt());
  }

  private static WebhookDelivery delivery(String id, WebhookDeliveryStatus status) {
    return new WebhookDelivery(
        id,
        "run-1",
        "default",
        "local",
        "https://hub.example/webhook",
        java.util.Map.of("X-Callback-Source", "ci"),
        "{\"status\":\"COMPLETED\"}",
        status,
        0,
        5,
        NOW,
        null,
        null,
        NOW,
        NOW);
  }
}
