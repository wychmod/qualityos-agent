package com.qualityos.web.api;

import com.qualityos.core.media.MediaAttachment;
import com.qualityos.core.media.MediaSecurityValidator;
import com.qualityos.core.media.MediaStore;
import com.qualityos.core.media.MediaValidationException;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.security.AccessAuthorizer;
import com.qualityos.core.security.DefaultAccessAuthorizer;
import com.qualityos.core.security.ForbiddenException;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.security.SessionAction;
import com.qualityos.core.session.Session;
import com.qualityos.core.session.SessionManager;
import com.qualityos.web.api.dto.MediaView;
import com.qualityos.web.common.ApiResponse;
import com.qualityos.web.error.ResourceNotFoundException;
import com.qualityos.web.project.ProjectScopeRequestSupport;
import com.qualityos.web.security.SecurityProperties;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * 受管媒体端点（PRD-Q04 FR-007，契约 {@code contracts/multimodal-media-api.md}）。
 *
 * <p>{@code POST /api/v1/media} 上传（multipart）；{@code GET /api/v1/media/{mediaId}} 流式下载。
 *
 * <p>三重授权：① {@link AccessAuthorizer#requireAuthenticated}（enforced 模式未认证 401）；② 作用域 {@link
 * ProjectScopeRequestSupport#reconcile}（头体冲突 400、越权 403）+ {@link
 * DefaultAccessAuthorizer#matchesProjectScope}（跨项目 403）；③ 带 {@code sessionId} 时还要过 {@link
 * AccessAuthorizer#requireSessionAccess}（会话越权 403、跨会话取图 403）。
 *
 * <p>下载响应固定带 {@code X-Content-Type-Options: nosniff} 与 {@code Cache-Control: no-store}：前者阻止浏览器把
 * 图片按其它类型嗅探执行，后者阻止带凭据的图片进入共享缓存。
 */
@RestController
@RequestMapping("/api/v1/media")
@SuppressFBWarnings(
    value = "SPRING_ENDPOINT",
    justification =
        "本组端点先过 018 AccessAuthorizer：上传与下载都要求已认证并做对象级授权；"
            + "SPRING_ENDPOINT 是无认证部署前提的通用提示，不适用于本控制器。")
public class MediaApiController {

  private static final Logger LOG = LoggerFactory.getLogger(MediaApiController.class);

  /** 缺省精细化档位。 */
  private static final String DEFAULT_DETAIL = "auto";

  /** 上传者的替代文本上限（只写进元数据，不进会话正文）。 */
  private static final int MAX_ALT_TEXT_CHARS = 512;

  private final MediaStore mediaStore;
  private final MediaSecurityValidator validator;
  private final SessionManager sessionManager;
  private final AccessAuthorizer authorizer;
  private final boolean enforced;

  /**
   * @param mediaStore 受管媒体存储
   * @param validator 安全校验器（与存储同一实例的上限来源）
   * @param sessionManager 会话查询（校验 {@code sessionId} 归属）
   * @param authorizer 对象级授权
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：全部参数均为注入的共享协作者（MediaStore / SessionManager / AccessAuthorizer），"
              + "本类不返回它们也不修改其内部集合。撤销条件：新增暴露这些字段的 getter 或 public 字段。")
  public MediaApiController(
      MediaStore mediaStore,
      MediaSecurityValidator validator,
      SessionManager sessionManager,
      AccessAuthorizer authorizer) {
    this(mediaStore, validator, sessionManager, authorizer, false);
  }

  /** 完整装配：由调用方给出 enforced 标志（与既有 Web 控制器同口径）。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：全部参数均为注入的共享协作者（MediaStore / MediaSecurityValidator / SessionManager / "
              + "AccessAuthorizer），本类不返回它们也不修改其内部集合。"
              + "撤销条件：新增暴露这些字段的 getter 或 public 字段。")
  public MediaApiController(
      MediaStore mediaStore,
      MediaSecurityValidator validator,
      SessionManager sessionManager,
      AccessAuthorizer authorizer,
      boolean enforced) {
    this.mediaStore = mediaStore;
    this.validator = validator;
    this.sessionManager = sessionManager;
    this.authorizer = authorizer;
    this.enforced = enforced;
  }

  /**
   * 从安全配置构造（生产路径）。
   *
   * <p><b>必须显式 {@code @Autowired}</b>：本类有三个构造器，Spring 无法自行判断用哪个（同 {@code Provider} / {@code
   * ModelConfig} 的踩坑记录）。
   */
  @org.springframework.beans.factory.annotation.Autowired
  public MediaApiController(
      MediaStore mediaStore,
      MediaSecurityValidator validator,
      SessionManager sessionManager,
      AccessAuthorizer authorizer,
      SecurityProperties securityProperties) {
    this(mediaStore, validator, sessionManager, authorizer, securityProperties.enforced());
  }

  /**
   * 上传一张图片并登记为受管附件。
   *
   * <p>校验顺序：认证 → 可选会话授权 → 作用域对账 → 字节（Magic Bytes / MIME / 体积）。任一步失败都不落库、不留文件。
   */
  @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ResponseEntity<ApiResponse<MediaView>> upload(
      @RequestParam(name = "file", required = false) MultipartFile file,
      @RequestParam(name = "sessionId", required = false) String sessionId,
      @RequestParam(name = "altText", required = false) String altText,
      @RequestParam(name = "detailLevel", required = false) String detailLevel,
      jakarta.servlet.http.HttpServletRequest httpRequest) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    if (file == null || file.isEmpty()) {
      throw MediaValidationException.empty();
    }
    // 先按声明的字节数拒绝超限载荷，避免把 5–25MB 的 multipart 内容整块读进堆内存。
    if (file.getSize() > validator.maxBytes()) {
      throw MediaValidationException.tooLarge(file.getSize(), validator.maxBytes());
    }
    try (ProjectContextHolder.Scope ignored =
        ProjectScopeRequestSupport.reconcile(httpRequest, null, null, principal, enforced)) {
      Optional<Session> session = Optional.empty();
      if (sessionId != null && !sessionId.isBlank()) {
        session = Optional.of(requireSession(sessionId.trim(), principal, SessionAction.RUN));
      }
      byte[] bytes;
      try {
        bytes = file.getBytes();
      } catch (IOException failure) {
        throw MediaValidationException.unreadable();
      }
      String mime = validator.validateUpload(file.getContentType(), bytes);
      String normalizedDetail = ImageDetail.normalize(detailLevel);
      String normalizedAlt = clampAltText(altText);
      MediaAttachment attachment =
          mediaStore.save(
              new MediaStore.SaveCommand(
                  bytes,
                  mime,
                  ProjectContextHolder.current().projectId(),
                  ProjectContextHolder.current().env(),
                  session.map(Session::id).orElse(null),
                  com.qualityos.core.run.RunContext.currentRunId(),
                  principal.isAuthenticated() ? principal.id() : null,
                  normalizedDetail,
                  normalizedAlt));
      LOG.info(
          "媒体已上传：mediaId={} mime={} bytes={}",
          safeText(attachment.mediaId()),
          safeText(attachment.mimeType()),
          attachment.sizeBytes());
      return ResponseEntity.status(HttpStatus.CREATED)
          .contentType(MediaType.APPLICATION_JSON)
          .body(
              ApiResponse.ok(
                  new MediaView(
                      attachment.mediaId(),
                      attachment.mimeType(),
                      attachment.sizeBytes(),
                      attachment.sha256(),
                      attachment.projectId(),
                      attachment.env(),
                      attachment.detailLevel(),
                      attachment.altText())));
    }
  }

  /**
   * 流式下载原始字节。
   *
   * <p>越权一律 403（不区分「不存在」与「不属于你」，避免按标识探测别人的图是否上传过）；格式非法 400；不存在 404。
   */
  @GetMapping("/{mediaId}")
  public ResponseEntity<StreamingResponseBody> download(@PathVariable String mediaId) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    // 路径变量里可能带 ../：先做格式校验（400），再查附件——绝不让穿越形态落到文件系统。
    if (!MediaSecurityValidator.isValidMediaId(mediaId)) {
      throw MediaValidationException.invalidMediaId(mediaId);
    }
    MediaAttachment attachment =
        mediaStore
            .find(mediaId)
            .orElseThrow(() -> new ResourceNotFoundException("媒体附件不存在: " + mediaId));
    if (!DefaultAccessAuthorizer.matchesProjectScope(
        principal, attachment.projectId(), attachment.env())) {
      throw new ForbiddenException("Access denied");
    }
    if (attachment.sessionId() != null && !attachment.sessionId().isBlank()) {
      Session session = requireSession(attachment.sessionId(), principal, SessionAction.READ);
      if (!session.id().equals(attachment.sessionId())) {
        throw new ForbiddenException("Access denied");
      }
    } else if (enforced && !unboundReadAllowed(principal, attachment.ownerPrincipalId())) {
      // 未绑定会话的上传：enforced 下只允许属主与管理员读取（无主附件 fail-closed）。
      throw new ForbiddenException("Access denied");
    }
    // 先解析 Content-Type 再开流：parseMediaType 对非法值抛 InvalidMediaTypeException，
    // 若放在 openStream 之后，异常会让已打开的句柄永远关不掉（无 finally 承接）。
    MediaType contentType = resolveContentType(attachment);
    // 打开失败在此处抛（不在 StreamingResponseBody 里抛），才能保证错误码走统一信封而不是"响应已提交"。
    InputStream stream;
    try {
      stream = mediaStore.openStream(attachment);
    } catch (IOException failure) {
      throw new MediaValidationException(MediaValidationException.Reason.UNREADABLE, "媒体附件读取失败");
    }
    StreamingResponseBody body =
        output -> {
          try (InputStream input = stream) {
            input.transferTo(output);
          }
        };
    return ResponseEntity.ok()
        .contentType(contentType)
        .contentLength(attachment.sizeBytes())
        .header("X-Content-Type-Options", "nosniff")
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            "inline; filename=\"" + encodedFileName(attachment.mediaId()) + "\"")
        .body(body);
  }

  /**
   * 下载响应的 Content-Type。
   *
   * <p>只信受控白名单：{@code media_attachments.mime_type} 理论上必然是上传时经校验的三种之一，但读取侧不复核就等于
   * 把「数据库一列」当成可信输入——脏值（历史行、人工改库、迁移 bug）会让响应 Content-Type 变成调用方指定的任意值。 白名单外一律按 {@code
   * application/octet-stream} 回，配合 {@code nosniff} 让浏览器只当字节流下载、绝不渲染。
   */
  private static MediaType resolveContentType(MediaAttachment attachment) {
    String mimeType = MediaSecurityValidator.normalizeMime(attachment.mimeType());
    if (!MediaSecurityValidator.isSupportedMime(mimeType)) {
      return MediaType.APPLICATION_OCTET_STREAM;
    }
    try {
      return MediaType.parseMediaType(mimeType);
    } catch (RuntimeException invalid) {
      return MediaType.APPLICATION_OCTET_STREAM;
    }
  }

  /** 未绑定会话附件的读取授权：管理员放行；其余必须已认证且为属主本人（无主附件 fail-closed）。 */
  private static boolean unboundReadAllowed(Principal principal, String ownerPrincipalId) {
    if (principal != null && principal.isAdmin()) {
      return true;
    }
    return principal != null
        && principal.isAuthenticated()
        && ownerPrincipalId != null
        && !ownerPrincipalId.isBlank()
        && ownerPrincipalId.equals(principal.id());
  }

  private Session requireSession(String sessionId, Principal principal, SessionAction action) {
    Session session =
        sessionManager
            .get(sessionId)
            .orElseThrow(() -> new ResourceNotFoundException("会话不存在: " + sessionId));
    authorizer.requireSessionAccess(principal, session, action);
    return session;
  }

  /** 文件名只由受控标识派生，仍做一次 URL 编码以杜绝引号 / 分号注入。 */
  private static String encodedFileName(String mediaId) {
    return URLEncoder.encode(mediaId, StandardCharsets.UTF_8);
  }

  /** 日志前净化（本地字面量写法，findsecbugs 只认这一形态）。 */
  private static String safeText(String value) {
    if (value == null) {
      return "";
    }
    return value.replaceAll("[\r\n]", "_");
  }

  private static String clampAltText(String altText) {
    if (altText == null) {
      return "";
    }
    String cleaned = altText.replaceAll("[\r\n]", " ");
    return cleaned.length() > MAX_ALT_TEXT_CHARS
        ? cleaned.substring(0, MAX_ALT_TEXT_CHARS)
        : cleaned;
  }

  /**
   * PRD-Q04：请求附图解析器的装配 Bean。
   *
   * <p>刻意放在本控制器里：上传端点与"按 mediaId 发图"是同一能力的两个方向，装配在一处就不会出现「能上传但发不出去」。 两个依赖都用 {@code ObjectProvider}
   * 可选注入——只跑 Web 切片的轻量上下文没有媒体装配，此时带图请求明确 400。
   */
  @org.springframework.context.annotation.Bean
  public static MediaReferenceResolver mediaReferenceResolver(
      org.springframework.beans.factory.ObjectProvider<MediaStore> mediaStore,
      org.springframework.beans.factory.ObjectProvider<MediaSecurityValidator>
          mediaSecurityValidator,
      SecurityProperties securityProperties) {
    MediaStore store = mediaStore.getIfAvailable();
    MediaSecurityValidator validator = mediaSecurityValidator.getIfAvailable();
    boolean enforced = securityProperties != null && securityProperties.enforced();
    return store == null || validator == null
        ? MediaReferenceResolver.disabled()
        : new MediaReferenceResolver(store, validator, enforced);
  }

  /** 精细化档位归一（{@code low | auto | high}，其余回落 {@code auto}）。 */
  static final class ImageDetail {

    private ImageDetail() {}

    static String normalize(String raw) {
      return com.qualityos.core.media.ImagePart.normalizeDetail(
          raw == null || raw.isBlank() ? DEFAULT_DETAIL : raw);
    }
  }
}
