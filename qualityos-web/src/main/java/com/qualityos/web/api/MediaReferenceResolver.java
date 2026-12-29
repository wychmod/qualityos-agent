package com.qualityos.web.api;

import com.qualityos.core.media.ContentPart;
import com.qualityos.core.media.ImagePart;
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
 *   <li>必须存在于当前 {@code (projectId, env)} → 404（不区分"不存在"与"属于别人"，避免按标识探测）；
 *   <li>绑定会话时必须属于目标会话 → 403（跨会话窃图）。
 * </ol>
 *
 * <p>只回传 {@link ImagePart} 元数据；字节由 provider 层按需从 {@link MediaStore} 读取，因此会话与审计里不会出现 Base64。
 */
public final class MediaReferenceResolver {

  private final MediaStore mediaStore;
  private final MediaSecurityValidator validator;

  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：MediaStore / MediaSecurityValidator 都是注入的只读协作者，本类只调用其方法，不返回也不修改它们。"
              + "撤销条件：新增暴露这些字段的 getter 或 public 字段。")
  public MediaReferenceResolver(MediaStore mediaStore, MediaSecurityValidator validator) {
    this.mediaStore = mediaStore;
    this.validator = validator;
  }

  /** 未装配媒体时的空解析器（含图请求一律按"附件不可用"拒绝，绝不静默丢图）。 */
  public static MediaReferenceResolver disabled() {
    return new MediaReferenceResolver(null, null);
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
      MediaAttachment attachment =
          mediaStore
              .findScoped(mediaId, project, env)
              .orElseThrow(() -> MediaValidationException.notFound(mediaId));
      if (attachment.sessionId() != null
          && !attachment.sessionId().isBlank()
          && sessionId != null
          && !attachment.sessionId().equals(sessionId)) {
        throw new ForbiddenException("所选图片不属于目标会话");
      }
      parts.add(attachment.toImagePart(ImagePart.DETAIL_AUTO, ""));
    }
    return List.copyOf(parts);
  }
}
