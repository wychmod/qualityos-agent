package com.qualityos.core.media;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 媒体安全校验（PRD-Q04 FR-003）：MIME 白名单 + Magic Bytes + 体积上限 + 单请求张数上限 + {@code mediaId} 格式。
 *
 * <p>Magic Bytes 直接检查流首 12 字节，零额外依赖、零 CVE 面（research R-03），因此不受伪造扩展名或伪造 {@code Content-Type}
 * 头影响。体积上限默认 5 MiB（{@code qualityos.media.max-bytes}），张数上限默认 8（{@code
 * qualityos.media.max-images-per-request}）。
 *
 * <p>本类无可变状态，可被虚拟线程并发调用。
 */
public final class MediaSecurityValidator {

  /** MIME 白名单。 */
  public static final String MIME_PNG = "image/png";

  /** JPEG。 */
  public static final String MIME_JPEG = "image/jpeg";

  /** WebP。 */
  public static final String MIME_WEBP = "image/webp";

  /** 默认单图体积上限（5 MiB）。 */
  public static final long DEFAULT_MAX_BYTES = 5L * 1024 * 1024;

  /** 默认单请求图片张数上限。 */
  public static final int DEFAULT_MAX_IMAGES_PER_REQUEST = 8;

  /** 读取 Magic Bytes 所需的字节数（WebP 需要看 0–11）。 */
  public static final int MAGIC_PROBE_BYTES = 12;

  /** WebP 的 {@code WEBP} 子类型标记在 RIFF 容器内的偏移（字节 8–11）。 */
  private static final int WEBP_SUBTYPE_OFFSET = 8;

  /** 受管标识格式。 */
  private static final Pattern MEDIA_ID_PATTERN = Pattern.compile("^med_[0-9a-f]{16,32}$");

  /*
   * 受支持图片格式的文件头（research R-03）。这些是公开的容器格式魔数（不是密钥）：
   * PNG 签名、JPEG SOI 段、RIFF 容器与 WebP 子类型。以 int 常量表达，既让「哪几个字节、什么顺序」一眼可读，
   * 也避免静态分析把公开魔数误判成硬编码凭据。
   */
  private static final int[] PNG_SIGNATURE = {0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};

  private static final int[] JPEG_SIGNATURE = {0xFF, 0xD8, 0xFF};
  private static final int[] RIFF_SIGNATURE = {0x52, 0x49, 0x46, 0x46};
  private static final int[] WEBP_SIGNATURE = {0x57, 0x45, 0x42, 0x50};

  private final long maxBytes;
  private final int maxImagesPerRequest;

  /** 默认上限的装配（5 MiB / 8 张）。 */
  public MediaSecurityValidator() {
    this(DEFAULT_MAX_BYTES, DEFAULT_MAX_IMAGES_PER_REQUEST);
  }

  /**
   * @param maxBytes 单图体积上限（{@code >= 1}）
   * @param maxImagesPerRequest 单请求张数上限（{@code >= 1}）
   * @throws IllegalArgumentException 任一值非正（启动期快速失败，绝不静默放宽）
   */
  public MediaSecurityValidator(long maxBytes, int maxImagesPerRequest) {
    if (maxBytes <= 0) {
      throw new IllegalArgumentException("maxBytes 必须大于 0");
    }
    if (maxImagesPerRequest <= 0) {
      throw new IllegalArgumentException("maxImagesPerRequest 必须大于 0");
    }
    this.maxBytes = maxBytes;
    this.maxImagesPerRequest = maxImagesPerRequest;
  }

  public long maxBytes() {
    return maxBytes;
  }

  public int maxImagesPerRequest() {
    return maxImagesPerRequest;
  }

  /** 是否为受支持的图片 MIME（大小写不敏感、忽略参数段）。 */
  public static boolean isSupportedMime(String mimeType) {
    String normalized = normalizeMime(mimeType);
    return MIME_PNG.equals(normalized)
        || MIME_JPEG.equals(normalized)
        || MIME_WEBP.equals(normalized);
  }

  /**
   * 归一 MIME：去参数（{@code ; charset=...}）、去空白、ASCII 小写。
   *
   * <p>ASCII 折叠用 char 循环，不用 {@code toLowerCase(Locale.ROOT)}（AGENTS §5 硬约定）。
   */
  public static String normalizeMime(String mimeType) {
    if (mimeType == null) {
      return "";
    }
    String value = mimeType.trim();
    int semicolon = value.indexOf(';');
    if (semicolon >= 0) {
      value = value.substring(0, semicolon);
    }
    StringBuilder folded = new StringBuilder(value.length());
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      folded.append(c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c);
    }
    return folded.toString().trim();
  }

  /** 校验标识格式（{@code ^med_[0-9a-f]{16,32}$}），失败抛 {@link MediaValidationException}。 */
  public static void requireValidMediaId(String mediaId) {
    if (mediaId == null || !MEDIA_ID_PATTERN.matcher(mediaId).matches()) {
      throw MediaValidationException.invalidMediaId(mediaId);
    }
  }

  /** 是否为合法标识（不抛异常的判定版本）。 */
  public static boolean isValidMediaId(String mediaId) {
    return mediaId != null && MEDIA_ID_PATTERN.matcher(mediaId).matches();
  }

  /**
   * 按流首若干字节判定真实图片类型。
   *
   * @param header 至少 {@link #MAGIC_PROBE_BYTES} 字节的头部（不足时按已读长度判定）
   * @return 命中的 MIME；无法识别时为 {@code null}
   */
  public static String detectMime(byte[] header) {
    if (header == null || header.length == 0) {
      return null;
    }
    if (startsWith(header, PNG_SIGNATURE)) {
      return MIME_PNG;
    }
    if (startsWith(header, JPEG_SIGNATURE)) {
      return MIME_JPEG;
    }
    if (header.length >= MAGIC_PROBE_BYTES
        && startsWith(header, RIFF_SIGNATURE)
        && matchesAt(header, WEBP_SIGNATURE, WEBP_SUBTYPE_OFFSET)) {
      return MIME_WEBP;
    }
    return null;
  }

  /**
   * 完整校验一次保存 / 上传：非空、体积、MIME 白名单、Magic Bytes 与声明一致。
   *
   * @param declaredMime 调用方声明的 MIME（不可信）
   * @param bytes 原始字节
   * @return 归一后的 MIME（白名单内的标准写法）
   * @throws MediaValidationException 任一校验失败
   */
  public String validate(String declaredMime, byte[] bytes) {
    if (bytes == null || bytes.length == 0) {
      throw MediaValidationException.empty();
    }
    if (bytes.length > maxBytes) {
      throw MediaValidationException.tooLarge(bytes.length, maxBytes);
    }
    return validateContent(declaredMime, bytes);
  }

  /**
   * 校验一次上传：体积上限 + 以 Magic Bytes 为主判定真实类型。
   *
   * <p>客户端声明的 {@code Content-Type} 不可信：仅当它是明确的受支持图片类型时才要求与 Magic Bytes 一致； 空白或通用的 {@code
   * application/octet-stream} 视为未声明，按探测出的真实类型入库（合法 PNG 不会被误拒）。 其它非白名单声明仍按不支持类型拒绝。
   *
   * @param declaredMime 调用方声明的 MIME（不可信，可空）
   * @param bytes 原始字节
   * @return 归一后的真实 MIME
   */
  public String validateUpload(String declaredMime, byte[] bytes) {
    if (bytes == null || bytes.length == 0) {
      throw MediaValidationException.empty();
    }
    if (bytes.length > maxBytes) {
      throw MediaValidationException.tooLarge(bytes.length, maxBytes);
    }
    String declared = normalizeMime(declaredMime);
    if (declared.isEmpty() || isGenericUploadMime(declared)) {
      String detected = detectMime(bytes);
      if (detected == null) {
        throw MediaValidationException.magicBytesMismatch(declared);
      }
      return validateContent(detected, bytes);
    }
    return validateContent(declared, bytes);
  }

  private static boolean isGenericUploadMime(String normalized) {
    return "application/octet-stream".equals(normalized)
        || "binary/octet-stream".equals(normalized);
  }

  /**
   * 校验已读入内存的字节（不含体积上限判定，供已确认大小的路径复用）。
   *
   * @param declaredMime 声明的 MIME
   * @param bytes 原始字节
   * @return 归一后的 MIME
   */
  public static String validateContent(String declaredMime, byte[] bytes) {
    if (bytes == null || bytes.length == 0) {
      throw MediaValidationException.empty();
    }
    String declared = normalizeMime(declaredMime);
    if (!isSupportedMime(declared)) {
      throw MediaValidationException.unsupportedMime(declaredMime);
    }
    String detected = detectMime(bytes);
    if (detected == null) {
      // 头部不是任何受支持格式：伪造后缀的脚本、文本等一律按「与声明不符」拒绝。
      throw MediaValidationException.magicBytesMismatch(declared);
    }
    if (!declared.equals(detected)) {
      throw MediaValidationException.magicBytesMismatch(declared);
    }
    return declared;
  }

  /**
   * 校验单次请求的图片张数。
   *
   * @param count 本次请求引用的图片数
   * @throws MediaValidationException 超过上限
   */
  public void validateCount(int count) {
    if (count > maxImagesPerRequest) {
      throw MediaValidationException.tooMany(count, maxImagesPerRequest);
    }
  }

  /**
   * 批量校验请求里引用的 {@code mediaId}：逐个校验格式并检查总张数。
   *
   * @param mediaIds 引用清单（可空）
   * @return 去重保序后的清单
   */
  public List<String> validateRequestMediaIds(List<String> mediaIds) {
    if (mediaIds == null || mediaIds.isEmpty()) {
      return List.of();
    }
    List<String> unique = new ArrayList<>(mediaIds.size());
    for (String mediaId : mediaIds) {
      requireValidMediaId(mediaId);
      if (!unique.contains(mediaId)) {
        unique.add(mediaId);
      }
    }
    validateCount(unique.size());
    return List.copyOf(unique);
  }

  /** 参考体积上限的读取上限（{@code maxBytes + 1}），流式路径用它判定"超限"。 */
  public int readLimit() {
    long limit = maxBytes + 1;
    return limit > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) limit;
  }

  private static boolean startsWith(byte[] data, int[] prefix) {
    return matchesAt(data, prefix, 0);
  }

  private static boolean matchesAt(byte[] data, int[] prefix, int offset) {
    if (data.length < offset + prefix.length) {
      return false;
    }
    for (int i = 0; i < prefix.length; i++) {
      if ((data[offset + i] & 0xFF) != prefix[i]) {
        return false;
      }
    }
    return true;
  }
}
