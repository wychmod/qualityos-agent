package com.qualityos.web.api;

import com.qualityos.core.media.ContentPart;
import com.qualityos.core.media.MediaAttachment;
import com.qualityos.core.media.MediaSecurityValidator;
import com.qualityos.core.media.MediaStore;
import com.qualityos.core.media.MediaValidationException;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.security.ForbiddenException;
import com.qualityos.core.security.Principal;
import java.util.ArrayList;
import java.util.List;

/**
 * 把请求里的 {@code mediaIds} 解析为可发送的图片块（PRD-Q04 契约 §2）。
 *
 * <p>固定判定顺序（任一步失败即拒绝，且<b>不</b>启动任何上游调用）：
 *
 * <ol>
 *   <li>标识格式与张数（{@code ^med_[0-9a-f]{16,32}$}、≤ {@code max-images-per-request}）→ 400；
 *   <li>必须存在于当前 {@code (projectId, env)}；存在但属于其它作用域 → 403，完全不存在 → 404；
 *   <li>目标会话为空但附件已绑定会话 → 403；
 *   <li>绑定会话时必须属于目标会话 → 403（跨会话窃图）；
 *   <li>未绑定会话的附件在 enforced 模式下必须属于当前主体（管理员例外），否则 403（防同项目用户绕过下载 403 读取他人上传）。
 * </ol>
 *
 * <p>只回传 {@link ImagePart} 元数据；字节由 provider 层按需从 {@link MediaStore} 读取，因此会话与审计里不会出现 Base64。
 */
public final class MediaReferenceResolver {

  private final MediaStore mediaStore;
  private final MediaSecurityValidator validator;
  private final boolean enforced;

  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：MediaStore / MediaSecurityValidator 都是注入的只读协作者，本类只调用其方法，不返回也不修改它们。"
              + "撤销条件：新增暴露这些字段的 getter 或 public 字段。")
  public MediaReferenceResolver(MediaStore mediaStore, MediaSecurityValidator validator) {
    this(mediaStore, validator, false);
  }

  /**
   * @param mediaStore 受管媒体存储
   * @param validator 安全校验器
   * @param enforced 是否强制认证模式（决定未绑定会话附件是否做属主校验）
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：MediaStore / MediaSecurityValidator 都是注入的只读协作者，本类只调用其方法，不返回也不修改它们。"
              + "撤销条件：新增暴露这些字段的 getter 或 public 字段。")
  public MediaReferenceResolver(
      MediaStore mediaStore, MediaSecurityValidator validator, boolean enforced) {
    this.mediaStore = mediaStore;
    this.validator = validator;
    this.enforced = enforced;
  }

  /** 未装配媒体时的空解析器（含图请求一律按"附件不可用"拒绝，绝不静默丢图）。 */
  public static MediaReferenceResolver disabled() {
    return new MediaReferenceResolver(null, null, false);
  }

  boolean enabled() {
    return mediaStore != null && validator != null;
  }

  /**
   * 解析本轮附图。
   *
   * @param mediaIds 请求里的图片标识（可空）
   * @param sessionId 目标会话（可空：平台级同步运行可给 null）
   * @param principal 已认证主体（用于判定"上传者本人"）
   * @return 图片块（顺序与请求一致，已去重）
   * @throws MediaValidationException 格式 / 张数 / 不存在
   * @throws ForbiddenException 跨会话
   */
  List<ContentPart> resolve(List<String> mediaIds, String sessionId, Principal principal) {
    if (mediaIds == null || mediaIds.isEmpty()) {
      return List.of();
    }
    if (!enabled()) {
      throw new MediaValidationException(
          MediaValidationException.Reason.NOT_FOUND, "本部署未启用媒体能力，无法引用图片");
    }
    List<String> unique = validator.validateRequestMediaIds(mediaIds);
    List<ContentPart> parts = new ArrayList<>(unique.size());
    String project = ProjectContextHolder.current().projectId();
    String env = ProjectContextHolder.current().env();
    for (String mediaId : unique) {
      MediaAttachment attachment = mediaStore.findScoped(mediaId, project, env).orElse(null);
      if (attachment == null) {
        // 存在但属于其它项目/环境 → 403（契约 §2）；完全不存在 → NOT_FOUND（HTTP 404）。
        if (mediaStore.find(mediaId).isPresent()) {
          throw new ForbiddenException("无权引用该图片");
        }
        throw MediaValidationException.notFound(mediaId);
      }
      String boundSession = attachment.sessionId();
      boolean hasBoundSession = boundSession != null && !boundSession.isBlank();
      boolean hasTargetSession = sessionId != null && !sessionId.isBlank();
      if (hasBoundSession && !hasTargetSession) {
        // 目标会话为空但附件已绑定会话：不允许无会话入口引用他人会话的图。
        throw new ForbiddenException("所选图片不属于目标会话");
      }
      if (hasBoundSession && !boundSession.equals(sessionId)) {
        throw new ForbiddenException("所选图片不属于目标会话");
      }
      if (!hasBoundSession && enforced && !ownerAllowed(principal, attachment.ownerPrincipalId())) {
        // 未绑定会话的上传：enforced 下只允许属主与管理员引用（与下载端点同口径）。
        throw new ForbiddenException("无权引用该图片");
      }
      parts.add(attachment.toImagePart());
    }
    return List.copyOf(parts);
  }

  /** 未绑定会话附件的属主校验：管理员放行；其余必须已认证且与 ownerPrincipalId 一致（无主附件 fail-closed）。 */
  private static boolean ownerAllowed(Principal principal, String ownerPrincipalId) {
    if (principal != null && principal.isAdmin()) {
      return true;
    }
    return principal != null
        && principal.isAuthenticated()
        && ownerPrincipalId != null
        && !ownerPrincipalId.isBlank()
        && ownerPrincipalId.equals(principal.id());
  }
}
