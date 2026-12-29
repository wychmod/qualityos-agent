package com.qualityos.boot.media;

import com.qualityos.core.media.MediaSecurityValidator;
import com.qualityos.core.media.MediaStore;
import com.qualityos.core.prompt.ImageTokenBudget;
import com.qualityos.storage.media.LocalManagedMediaStore;
import com.qualityos.storage.media.MediaAttachmentRepository;
import java.nio.file.Path;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 受管媒体装配（PRD-Q04）：安全校验器、本地存储、图片 token 预算。
 *
 * <p>字节落在 {@code <workspace.root>/media/<projectId>/<env>/}——与 SQLite、agents、skills 共用同一个工作区根， 因此
 * {@code qualityos.root} 覆盖时会一起搬家（与 27 节口径一致）。
 *
 * <p>{@link MediaStore} 以接口暴露同一实例：provider 翻译多模态消息、MCP 截图回填与 REST 上传三处共享，绝不各自 new 一份 （否则
 * 「上传的文件读不到」这类问题只会在某一条链路上出现）。
 */
@Configuration
@EnableConfigurationProperties(MediaProperties.class)
public class MediaConfiguration {

  /** 安全校验器：Web 上传入口与存储实现共用同一个上限来源。 */
  @Bean
  public MediaSecurityValidator mediaSecurityValidator(MediaProperties properties) {
    return new MediaSecurityValidator(properties.maxBytes(), properties.maxImagesPerRequest());
  }

  /** 本地受管媒体存储。 */
  @Bean
  public MediaStore mediaStore(
      MediaAttachmentRepository repository,
      MediaSecurityValidator mediaSecurityValidator,
      @Value("${workspace.root:.qualityos}") String workspaceRoot) {
    return new LocalManagedMediaStore(
        repository, mediaSecurityValidator, Path.of(workspaceRoot), Clock.systemUTC());
  }

  /** 图片 token 估算基线（供 {@code PromptBuilder} 计入上下文预算）。 */
  @Bean
  public ImageTokenBudget imageTokenBudget(MediaProperties properties) {
    return new ImageTokenBudget(
        properties.tokens().low(), properties.tokens().auto(), properties.tokens().high());
  }
}
