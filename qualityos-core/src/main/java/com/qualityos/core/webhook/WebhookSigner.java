package com.qualityos.core.webhook;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * HMAC-SHA256 回调签名（research §R-03）。
 *
 * <p>签名串是 {@code timestamp + "." + rawPayloadUtf8}，而不是只签正文：把时间戳纳入签名，接收方才能同时校验
 * 「内容没被篡改」与「不是重放」——只签正文时，任何一次被截获的合法投递都可以被无限重放。
 *
 * <p>请求头：
 *
 * <pre>
 *   X-QualityOS-Delivery-Id: whd_...
 *   X-QualityOS-Timestamp:   &lt;epoch seconds&gt;
 *   X-QualityOS-Signature:   v1=&lt;lowercase hex&gt;
 * </pre>
 *
 * <p>{@code v1=} 前缀是刻意的版本位：将来换算法（v2=SHA-512 或换签名串拼接）时，接收方可以按前缀分流，不必一次性切换。
 *
 * <p>密钥为空时<b>不降级</b>：直接抛 {@link IllegalStateException}，让装配期与投递期都失败快。给一条「没配密钥就发无签名
 * 请求」的退路，等于把「接收方误以为签名有效」变成默认行为。
 */
public final class WebhookSigner {

  /** 签名头名。 */
  public static final String HEADER_SIGNATURE = "X-QualityOS-Signature";

  /** 时间戳头名。 */
  public static final String HEADER_TIMESTAMP = "X-QualityOS-Timestamp";

  /** 投递标识头名。 */
  public static final String HEADER_DELIVERY_ID = "X-QualityOS-Delivery-Id";

  /** 签名版本前缀。 */
  public static final String SIGNATURE_PREFIX = "v1=";

  private static final String ALGORITHM = "HmacSHA256";

  private final byte[] secret;

  /**
   * @param secret 共享密钥；空白表示未配置（签名时抛 {@link IllegalStateException}）
   */
  public WebhookSigner(String secret) {
    this.secret =
        (secret == null || secret.isBlank())
            ? new byte[0]
            : secret.getBytes(StandardCharsets.UTF_8);
  }

  /** 是否已配置密钥。 */
  public boolean configured() {
    return secret.length > 0;
  }

  /**
   * 计算签名。
   *
   * @param timestamp 投递时刻（秒级精度；毫秒会被截断，因为头部只带秒）
   * @param payloadJson 回调正文原文
   * @return {@code v1=<lowercase hex>}
   * @throws IllegalStateException 未配置密钥
   */
  public String sign(Instant timestamp, String payloadJson) {
    return SIGNATURE_PREFIX + hex(hmac(timestamp, payloadJson));
  }

  /**
   * 独立校验入口（接收方与测试共用同一口径）。
   *
   * @param signature 收到的签名头原文
   * @param timestamp 收到的时间戳头原文（秒）
   * @param payloadJson 收到的正文原文
   * @return 是否匹配
   */
  public boolean verify(String signature, String timestamp, String payloadJson) {
    if (signature == null || timestamp == null || !configured()) {
      return false;
    }
    long seconds;
    try {
      seconds = Long.parseLong(timestamp.trim());
    } catch (NumberFormatException malformed) {
      return false;
    }
    String expected = sign(Instant.ofEpochSecond(seconds), payloadJson);
    return constantTimeEquals(expected, signature);
  }

  /** 供调用方填头用的时间戳字符串。 */
  public static String timestampHeader(Instant timestamp) {
    return Long.toString(timestamp.getEpochSecond());
  }

  private byte[] hmac(Instant timestamp, String payloadJson) {
    if (!configured()) {
      throw new IllegalStateException("qualityos.webhooks.signing-secret 未配置，拒绝投递未签名回调");
    }
    String signingInput =
        timestampHeader(timestamp) + "." + (payloadJson == null ? "" : payloadJson);
    try {
      Mac mac = Mac.getInstance(ALGORITHM);
      mac.init(new SecretKeySpec(secret, ALGORITHM));
      return mac.doFinal(signingInput.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException | InvalidKeyException failure) {
      // 算法与密钥都在 JDK 里，走到这里只可能是运行环境被裁剪；按不可投递处理，绝不发无签名请求。
      throw new IllegalStateException("HMAC-SHA256 不可用", failure);
    }
  }

  private static String hex(byte[] bytes) {
    StringBuilder hex = new StringBuilder(bytes.length * 2);
    for (byte value : bytes) {
      hex.append(Character.forDigit((value >> 4) & 0xF, 16));
      hex.append(Character.forDigit(value & 0xF, 16));
    }
    return hex.toString();
  }

  /** 定长时间比较：逐字节异或累加，避免按首个不同字节提前返回而泄漏前缀信息。 */
  private static boolean constantTimeEquals(String expected, String actual) {
    byte[] left = expected.getBytes(StandardCharsets.UTF_8);
    byte[] right = actual.getBytes(StandardCharsets.UTF_8);
    if (left.length != right.length) {
      return false;
    }
    int diff = 0;
    for (int i = 0; i < left.length; i++) {
      diff |= left[i] ^ right[i];
    }
    return diff == 0;
  }
}
