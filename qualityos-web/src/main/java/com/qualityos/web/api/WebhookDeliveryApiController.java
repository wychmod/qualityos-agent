package com.qualityos.web.api;

import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.security.AccessAuthorizer;
import com.qualityos.core.security.DefaultAccessAuthorizer;
import com.qualityos.core.security.ForbiddenException;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.webhook.WebhookDelivery;
import com.qualityos.core.webhook.WebhookDeliveryStatus;
import com.qualityos.core.webhook.WebhookDeliveryStore;
import com.qualityos.core.webhook.WebhookDispatcher;
import com.qualityos.core.webhook.WebhookUrlValidator;
import com.qualityos.web.api.dto.WebhookDeliveryView;
import com.qualityos.web.common.ApiResponse;
import com.qualityos.web.error.ResourceNotFoundException;
import com.qualityos.web.project.ProjectScopeRequestSupport;
import com.qualityos.web.security.SecurityProperties;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 回调投递的管理端（PRD-Q05 / 契约 §3）。
 *
 * <p>三重授权与 034 的清理端点是同一口径：
 *
 * <ol>
 *   <li>{@link AccessAuthorizer#requireAuthenticated}（enforced 模式未认证 401）；
 *   <li>{@link ProjectScopeRequestSupport#reconcile}（头体冲突 400、越权项目 403）；
 *   <li>{@link DefaultAccessAuthorizer#matchesProjectScope}（按记录自身作用域再看一次——跨项目读别人的 {@code
 *       deliveryId} 必须 403，而不是被列表过滤掉假装不存在）。
 * </ol>
 *
 * <p><b>绝不回显签名密钥或原始回调头值</b>：视图里只有头名清单。投递记录本身也不存密钥——签名每次投递现算。
 */
@RestController
@RequestMapping("/api/v1/webhooks/deliveries")
@SuppressFBWarnings(
    value = {"SPRING_ENDPOINT", "CT_CONSTRUCTOR_THROW"},
    justification =
        "本组端点先过 018 AccessAuthorizer.requireAuthenticated，再逐条做作用域与对象级校验；"
            + "SPRING_ENDPOINT 针对的是「无认证部署」这一通用提示，不适用于本控制器。"
            + "CT_CONSTRUCTOR_THROW 同样是误报：构造器只做字段赋值与一次标志位映射，自身不抛异常。"
            + "撤销条件：构造器开始执行可失败的副作用或把 this 传出。")
public class WebhookDeliveryApiController {

  private static final Logger LOG = LoggerFactory.getLogger(WebhookDeliveryApiController.class);

  /** 列表条数上限（与 034 预览同量级）。 */
  private static final int MAX_LIMIT = 100;

  private final WebhookDeliveryStore deliveryStore;
  private final WebhookDispatcher dispatcher;
  private final WebhookUrlValidator validator;
  private final AccessAuthorizer authorizer;
  private final boolean enforced;
  private final java.time.Clock clock;

  /**
   * 轻量装配（无投递器 / 无校验器）：只读查询可用，重放只改记录状态、不立即触发投递。
   *
   * @param deliveryStore 投递记录存储
   * @param authorizer 对象级授权
   */
  public WebhookDeliveryApiController(
      WebhookDeliveryStore deliveryStore, AccessAuthorizer authorizer) {
    this(deliveryStore, null, null, authorizer, false, java.time.Clock.systemUTC());
  }

  /**
   * 完整装配。
   *
   * @param deliveryStore 投递记录存储
   * @param dispatcher 投递器（重放后立即触发一次投递）；null 表示本部署未启用轮询
   * @param validator 投递前沙箱校验；null 表示重放不做二次校验（仍然受受理期结果约束）
   * @param authorizer 对象级授权
   * @param enforced 是否强制认证（决定作用域越权的判定口径）
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：全部参数均为注入的共享协作者（存储 / 投递器 / 校验器 / 授权器），"
              + "本类不返回它们也不修改其内部集合。撤销条件：新增暴露这些字段的 getter 或 public 字段。")
  public WebhookDeliveryApiController(
      WebhookDeliveryStore deliveryStore,
      WebhookDispatcher dispatcher,
      WebhookUrlValidator validator,
      AccessAuthorizer authorizer,
      boolean enforced) {
    this(deliveryStore, dispatcher, validator, authorizer, enforced, java.time.Clock.systemUTC());
  }

  /**
   * 完整装配（带可注入时钟，重放时间戳可测）。
   *
   * @param deliveryStore 投递记录存储
   * @param dispatcher 投递器（重放后立即触发一次投递）；null 表示本部署未启用轮询
   * @param validator 投递前沙箱校验；null 表示重放不做二次校验（仍然受受理期结果约束）
   * @param authorizer 对象级授权
   * @param enforced 是否强制认证（决定作用域越权的判定口径）
   * @param clock 时钟（重放时写入 {@code next_retry_at} / {@code updated_at}）
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：全部参数均为注入的共享协作者（存储 / 投递器 / 校验器 / 授权器 / 时钟），"
              + "本类不返回它们也不修改其内部集合。撤销条件：新增暴露这些字段的 getter 或 public 字段。")
  public WebhookDeliveryApiController(
      WebhookDeliveryStore deliveryStore,
      WebhookDispatcher dispatcher,
      WebhookUrlValidator validator,
      AccessAuthorizer authorizer,
      boolean enforced,
      java.time.Clock clock) {
    this.deliveryStore = deliveryStore;
    this.dispatcher = dispatcher;
    this.validator = validator;
    this.authorizer = authorizer;
    this.enforced = enforced;
    this.clock = clock == null ? java.time.Clock.systemUTC() : clock;
  }

  /**
   * 生产装配：由安全配置决定 enforced。
   *
   * <p><b>必须显式 {@code @Autowired}</b>：本类有三个构造器，Spring 无法自行判断用哪个（同 {@code MediaApiController}
   * 的踩坑记录）。
   */
  @org.springframework.beans.factory.annotation.Autowired
  public WebhookDeliveryApiController(
      WebhookDeliveryStore deliveryStore,
      ObjectProvider<WebhookDispatcher> dispatcher,
      ObjectProvider<WebhookUrlValidator> validator,
      AccessAuthorizer authorizer,
      SecurityProperties securityProperties,
      java.time.Clock clock) {
    this(
        deliveryStore,
        dispatcher.getIfAvailable(),
        validator.getIfAvailable(),
        authorizer,
        securityProperties.enforced(),
        clock);
  }

  /**
   * 按状态 / 运行列出投递记录（只读）。
   *
   * <p>恒按调用方自己的 {@code (projectId, env)} 过滤：传别人的作用域没有意义，因为 {@code reconcile} 已经把它钉死成调用方的。
   */
  @GetMapping
  public ApiResponse<List<WebhookDeliveryView>> list(
      @RequestParam(required = false) String status,
      @RequestParam(required = false) String runId,
      @RequestParam(required = false) Integer limit,
      HttpServletRequest httpRequest,
      HttpServletResponse response) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    try (ProjectContextHolder.Scope ignored =
        ProjectScopeRequestSupport.reconcile(httpRequest, null, null, principal, enforced)) {
      response.setHeader("Cache-Control", "no-store");
      WebhookDeliveryStatus parsed = parseStatus(status);
      int effective = limit == null ? MAX_LIMIT : limit;
      if (effective < 1 || effective > MAX_LIMIT) {
        throw new IllegalArgumentException("limit 必须在 1–" + MAX_LIMIT + " 之间");
      }
      ProjectContext scope = ProjectContextHolder.current();
      List<WebhookDelivery> rows =
          deliveryStore.list(parsed, runId, scope.projectId(), scope.env(), effective);
      return ApiResponse.ok(rows.stream().map(WebhookDeliveryView::from).toList());
    }
  }

  /**
   * 人工重放一条死信 / 沙箱拦截的投递。
   *
   * <p>顺序：认证 → 作用域对账 → 取记录（不存在 404）→ 对象级作用域（跨项目 403）→ 状态可重放（否则 409）→ 重新过沙箱 （拒绝 403）→ 置 {@code
   * PENDING} 并立刻尝试一次。
   */
  @PostMapping("/{deliveryId}/replay")
  public ResponseEntity<ApiResponse<WebhookDeliveryView>> replay(
      @PathVariable String deliveryId,
      HttpServletRequest httpRequest,
      HttpServletResponse response) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    try (ProjectContextHolder.Scope ignored =
        ProjectScopeRequestSupport.reconcile(httpRequest, null, null, principal, enforced)) {
      // 先按标识取记录（跨项目记录也要能取到，才能判 403 而不是假装 404）。
      WebhookDelivery delivery =
          deliveryStore
              .find(deliveryId)
              .orElseThrow(() -> new ResourceNotFoundException("投递记录不存在: " + deliveryId));
      if (!DefaultAccessAuthorizer.matchesProjectScope(
          principal, delivery.projectId(), delivery.env())) {
        throw new ForbiddenException("Access denied");
      }
      if (!delivery.status().replayable()) {
        // 409：状态前提不成立（不是作用域问题），语义上属于「当前资源状态不允许这个操作」。
        throw new com.qualityos.web.error.ConflictException(
            "只有 DEAD_LETTER / FAILED_SANDBOX 的投递可以重放，当前状态: " + delivery.status().name());
      }
      if (validator != null) {
        // 白名单在两次投递之间被改小：重放会被拒，记录保持原状（仍是 FAILED_SANDBOX），调用方拿到 403。
        validator.validate(delivery.callbackUrl());
      }
      boolean replayed = deliveryStore.replay(deliveryId, clock.instant());
      WebhookDelivery refreshed = deliveryStore.find(deliveryId).orElse(delivery);
      if (replayed && dispatcher != null) {
        // 立即尝试一次：不让管理员等下一轮轮询（轮询间隔可能是秒级）。
        try {
          dispatcher.dispatch(refreshed);
          refreshed = deliveryStore.find(deliveryId).orElse(refreshed);
        } catch (RuntimeException failure) {
          // 投递抛异常不该让重放接口 500：记录状态已经改回 PENDING，下一轮轮询会再试。
          LOG.warn(
              "重放投递立即执行失败（下一轮轮询重试）：deliveryId={} error={}",
              deliveryId.replaceAll("[\r\n]", "_"),
              failure.getMessage() == null
                  ? failure.getClass().getSimpleName()
                  : failure.getMessage().replaceAll("[\r\n]", "_"));
        }
      }
      response.setHeader("Cache-Control", "no-store");
      return ResponseEntity.status(HttpStatus.OK)
          .body(ApiResponse.ok(WebhookDeliveryView.from(refreshed)));
    }
  }

  /** 状态过滤：未知值 400（而不是静默当成「不过滤」）。 */
  private static WebhookDeliveryStatus parseStatus(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    Optional<WebhookDeliveryStatus> parsed =
        java.util.Arrays.stream(WebhookDeliveryStatus.values())
            .filter(status -> status.name().equals(value.trim()))
            .findFirst();
    return parsed.orElseThrow(() -> new IllegalArgumentException("未知投递状态：" + value));
  }
}
