package com.qualityos.core.media;

/**
 * 媒体校验失败（PRD-Q04 FR-003）：MIME 非白名单、Magic Bytes 与声明不符、超出体积 / 张数上限、标识格式非法、路径越界。
 *
 * <p>消息由系统构造、<b>不含</b>调用方自由输入与二进制片段（只可能出现 {@code mediaId} 形态的受控标识），Web 层统一映射为 HTTP 400 五字段信封。
 */
public class MediaValidationException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** 稳定原因码，供前端 / CLI 做可判别处理。 */
  public enum Reason {
    /** MIME 不在白名单。 */
    UNSUPPORTED_MIME,
    /** 文件头与声明的 MIME 不符（伪造后缀）。 */
    MAGIC_BYTES_MISMATCH,
    /** 超过单图体积上限。 */
    TOO_LARGE,
    /** 超过单次请求图片张数上限。 */
    TOO_MANY,
    /** 内容为空。 */
    EMPTY,
    /** 标识格式非法或路径越界。 */
    INVALID_MEDIA_ID,
    /** 附件不存在或不属于当前作用域。 */
    NOT_FOUND,
    /** 读取字节失败。 */
    UNREADABLE
  }

  private final Reason reason;

  public MediaValidationException(Reason reason, String message) {
    super(message);
    this.reason = reason;
  }

  public Reason reason() {
    return reason;
  }

  /** 便捷工厂：MIME 非白名单。 */
  public static MediaValidationException unsupportedMime(String mimeType) {
    return new MediaValidationException(
        Reason.UNSUPPORTED_MIME,
        "不支持的图片类型（仅允许 image/png、image/jpeg、image/webp）: " + safeLabel(mimeType));
  }

  /** 便捷工厂：Magic Bytes 与声明不符。 */
  public static MediaValidationException magicBytesMismatch(String mimeType) {
    return new MediaValidationException(
        Reason.MAGIC_BYTES_MISMATCH, "文件内容与图片类型不符（疑似伪造扩展名）: " + safeLabel(mimeType));
  }

  /** 便捷工厂：超出单图体积上限。 */
  public static MediaValidationException tooLarge(long sizeBytes, long maxBytes) {
    return new MediaValidationException(
        Reason.TOO_LARGE, "图片超过体积上限（" + sizeBytes + " > " + maxBytes + " 字节）");
  }

  /** 便捷工厂：超出张数上限。 */
  public static MediaValidationException tooMany(int count, int maxCount) {
    return new MediaValidationException(
        Reason.TOO_MANY, "单次请求图片数量超过上限（" + count + " > " + maxCount + "）");
  }

  /** 便捷工厂：内容为空。 */
  public static MediaValidationException empty() {
    return new MediaValidationException(Reason.EMPTY, "图片内容为空");
  }

  /** 便捷工厂：标识格式非法。 */
  public static MediaValidationException invalidMediaId(String mediaId) {
    return new MediaValidationException(
        Reason.INVALID_MEDIA_ID, "mediaId 格式非法: " + safeLabel(mediaId));
  }

  /** 便捷工厂：附件不存在。 */
  public static MediaValidationException notFound(String mediaId) {
    return new MediaValidationException(Reason.NOT_FOUND, "媒体附件不存在: " + safeLabel(mediaId));
  }

  /** 便捷工厂：读取失败。 */
  public static MediaValidationException unreadable() {
    return new MediaValidationException(Reason.UNREADABLE, "媒体附件读取失败");
  }

  /** 只允许受控标识形态出现在消息里：截断并剥离换行，防止把调用方原文回显到日志 / 响应。 */
  private static String safeLabel(String value) {
    if (value == null) {
      return "";
    }
    String cleaned = value.replaceAll("[\r\n]", "_");
    return cleaned.length() > 80 ? cleaned.substring(0, 80) : cleaned;
  }
}
