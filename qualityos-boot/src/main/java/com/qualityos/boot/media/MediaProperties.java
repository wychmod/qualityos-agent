package com.qualityos.boot.media;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 多模态媒体配置（{@code qualityos.media.*}，PRD-Q04 契约 §4）。
 *
 * <p>默认值与 PRD 一致：单图 5 MiB、单请求 8 张、保留最近 2 轮原图、图片 token 估算 {@code low=85 / auto=512 / high=1024}。
 * 启动期做范围校验（fail-fast）：非法值绝不静默回落，否则「上限被配成 0」会让所有上传都莫名 400。
 *
 * @param maxBytes 单图体积上限（{@code >= 1}，默认 5 MiB）
 * @param maxImagesPerRequest 单请求图片张数上限（{@code >= 1}，默认 8）
 * @param retainRecentImageTurns 保留原图的最近历史轮数（{@code >= 0}，默认 2）
 * @param tokens 图片 token 估算基线
 */
@ConfigurationProperties(prefix = "qualityos.media")
public record MediaProperties(
    @DefaultValue("5242880") long maxBytes,
    @DefaultValue("8") int maxImagesPerRequest,
    @DefaultValue("2") int retainRecentImageTurns,
    @DefaultValue Tokens tokens) {

  public MediaProperties {
    if (maxBytes <= 0) {
      throw new IllegalArgumentException("qualityos.media.max-bytes 必须大于 0");
    }
    if (maxImagesPerRequest <= 0) {
      throw new IllegalArgumentException("qualityos.media.max-images-per-request 必须大于 0");
    }
    if (retainRecentImageTurns < 0) {
      throw new IllegalArgumentException("qualityos.media.retain-recent-image-turns 不能为负");
    }
    tokens = tokens == null ? Tokens.defaults() : tokens;
  }

  /** 默认配置。 */
  public static MediaProperties defaults() {
    return new MediaProperties(5242880L, 8, 2, Tokens.defaults());
  }

  /**
   * 图片 token 估算基线（按 {@code detailLevel}）。
   *
   * @param low 低精细化（默认 85）
   * @param auto 自动（默认 512）
   * @param high 高精细化（默认 1024）
   */
  public record Tokens(
      @DefaultValue("85") int low, @DefaultValue("512") int auto, @DefaultValue("1024") int high) {

    public Tokens {
      if (low <= 0 || auto <= 0 || high <= 0) {
        throw new IllegalArgumentException("qualityos.media.tokens.* 必须全部大于 0");
      }
    }

    static Tokens defaults() {
      return new Tokens(85, 512, 1024);
    }

    /** 按档位取基线；未知档位按 {@code auto}。 */
    public int of(String detailLevel) {
      if (detailLevel == null) {
        return auto;
      }
      return switch (detailLevel.trim()) {
        case "low" -> low;
        case "high" -> high;
        default -> auto;
      };
    }
  }
}
