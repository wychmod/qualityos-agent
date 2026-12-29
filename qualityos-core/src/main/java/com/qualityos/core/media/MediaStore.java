package com.qualityos.core.media;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Optional;

/**
 * 受管媒体存储 SPI（PRD-Q04 FR-003 / FR-005 / FR-006）。
 *
 * <p>职责边界：<b>只</b>负责「字节 + 轻量元数据」的落盘与回读，不做鉴权、不做 MIME / 体积判定（那些在 {@link MediaSecurityValidator} 与 Web
 * 层各自一处）。实现约束（AGENTS §5 与 069 任务铁律）：
 *
 * <ul>
 *   <li>流式 SHA-256 与磁盘写入必须在数据库事务<b>之外</b>完成，DB 保存失败时删除已落盘的孤儿文件；
 *   <li>以 {@code toRealPath().startsWith(root.toRealPath())} 与 {@code !Files.isSymbolicLink}
 *       双重防路径穿越；
 *   <li>不持有 API 之外的可变状态，方法可被虚拟线程并发调用（不得在阻塞 IO 外层包 {@code synchronized}）。
 * </ul>
 */
public interface MediaStore {

  /**
   * 落盘并登记一条受管附件。
   *
   * @param command 保存命令（字节、声明 MIME、作用域与归属）
   * @return 已登记的轻量元数据（含 {@code mediaId} 与 {@code sha256}）
   * @throws MediaValidationException 校验失败（体积 / MIME / Magic Bytes / 空内容）
   */
  MediaAttachment save(SaveCommand command);

  /**
   * 按标识查找（不校验作用域；调用方必须自行做 {@code DefaultAccessAuthorizer.matchesProjectScope}）。
   *
   * @param mediaId 受管附件标识
   * @return 元数据；不存在 / 标识格式非法时为 {@link Optional#empty()}
   */
  Optional<MediaAttachment> find(String mediaId);

  /**
   * 按标识与作用域查找（{@code projectId} 与 {@code env} 必须同时匹配）。
   *
   * @param mediaId 受管附件标识
   * @param projectId 期望项目
   * @param env 期望环境
   * @return 元数据；不存在或不属于该作用域时为 {@link Optional#empty()}
   */
  Optional<MediaAttachment> findScoped(String mediaId, String projectId, String env);

  /**
   * 读取完整字节（受 {@code maxBytes} 约束，超限即抛，不会把超大文件整读进堆）。
   *
   * @param attachment 已登记的元数据
   * @return 原始字节
   * @throws MediaValidationException 文件缺失、越界、超限或读取失败
   */
  byte[] readBytes(MediaAttachment attachment);

  /**
   * 打开字节流（供 REST 端点流式下发；调用方负责关闭）。
   *
   * @param attachment 已登记的元数据
   * @return 文件字节流
   * @throws IOException 打开失败
   * @throws MediaValidationException 路径越界或符号链接
   */
  InputStream openStream(MediaAttachment attachment) throws IOException;

  /**
   * 删除一条附件（元数据与磁盘文件）。用于孤儿补偿与测试收尾。
   *
   * @param mediaId 受管附件标识
   * @return 是否确实删除了元数据行
   */
  boolean delete(String mediaId);

  /**
   * 保存命令。
   *
   * <p>PRD-Q04：{@code detailLevel} / {@code altText} 随元数据持久化（Flyway V26），供后续引用时 按档位计算图片 token
   * 预算并保留替代文本。
   */
  record SaveCommand(
      byte[] bytes,
      String mimeType,
      String projectId,
      String env,
      String sessionId,
      String runId,
      String ownerPrincipalId,
      String detailLevel,
      String altText) {

    public SaveCommand {
      bytes = bytes == null ? new byte[0] : bytes.clone();
      mimeType = mimeType == null ? "" : mimeType.trim();
      detailLevel = ImagePart.normalizeDetail(detailLevel);
      altText = altText == null ? "" : altText;
    }

    /** 兼容构造：未指定精细化 / 替代文本时按默认值补齐。 */
    public SaveCommand(
        byte[] bytes,
        String mimeType,
        String projectId,
        String env,
        String sessionId,
        String runId,
        String ownerPrincipalId) {
      this(
          bytes,
          mimeType,
          projectId,
          env,
          sessionId,
          runId,
          ownerPrincipalId,
          ImagePart.DETAIL_AUTO,
          "");
    }

    @Override
    public byte[] bytes() {
      return bytes.clone();
    }
  }

  /** 批量保存的便捷封装：按命令顺序逐个保存，任一失败即抛出（已落盘的由实现负责补偿清理）。 */
  default List<MediaAttachment> saveAll(List<SaveCommand> commands) {
    if (commands == null || commands.isEmpty()) {
      return List.of();
    }
    return commands.stream().map(this::save).toList();
  }
}
