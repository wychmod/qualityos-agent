package com.qualityos.core.artifact;

import java.io.InputStream;
import java.time.Duration;

/**
 * 证据字节的存储端（PRD-Q05 / FR-006）。
 *
 * <p>两个实现：{@code LocalManagedBlobStore}（默认，落在工作区受管目录，零外部依赖）与 {@code S3CompatibleBlobStore}（纯 JDK
 * SigV4，对接 MinIO / AWS S3 / 阿里云 OSS 兼容协议）。
 *
 * <p>契约的三个硬点：
 *
 * <ol>
 *   <li>{@link #put} 返回<b>实际写入后重算</b>的 SHA-256 与字节数——由存储端而不是调用方计算，避免「上传前摘要」 与「真正落盘的内容」不是同一份；
 *   <li>{@link #presign} 只在支持预签名的后端上有意义，本地后端返回 {@code null}（调用方回落到自己的下载端点）；
 *   <li>凭证缺失时 {@link #put} / {@link #presign} 直接抛 {@link IllegalStateException} 失败快，绝不退化成匿名上传。
 * </ol>
 */
public interface ArtifactBlobStore {

  /** 后端名（{@link TestEvidence#BACKEND_LOCAL} / {@link TestEvidence#BACKEND_S3}）。 */
  String backend();

  /**
   * 写入对象。
   *
   * @param key 对象键（后端内唯一；调用方保证不含 {@code ..} 与前导分隔符）
   * @param content 字节内容
   * @param contentType 内容类型（写进对象元数据）
   * @return 实际写入结果的摘要
   */
  PutResult put(String key, byte[] content, String contentType);

  /**
   * 读取对象；不存在时抛 {@link ArtifactStorageException}（而不是返回空流）。
   *
   * @param key 对象键
   * @return 可关闭的字节流
   */
  InputStream get(String key);

  /** 查询对象是否存在及其字节数；不存在返回 {@code null}。 */
  BlobMetadata head(String key);

  /**
   * 生成一个限时只读下载链接。
   *
   * @param key 对象键
   * @param ttl 有效期
   * @return 预签名 URL；本后端不支持时返回 {@code null}（调用方回落到自己的下载端点）
   */
  String presign(String key, Duration ttl);

  /**
   * 删除对象。
   *
   * @return {@code true} 表示确实删掉了；{@code false} 表示对象本来就不存在
   */
  boolean delete(String key);

  /**
   * 写入结果。
   *
   * @param sizeBytes 实际字节数
   * @param sha256 实际内容的 SHA-256（小写 hex）
   */
  record PutResult(long sizeBytes, String sha256) {}

  /**
   * 对象元数据。
   *
   * @param sizeBytes 字节数
   * @param contentType 内容类型
   */
  record BlobMetadata(long sizeBytes, String contentType) {}
}
