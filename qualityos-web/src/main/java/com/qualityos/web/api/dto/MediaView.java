package com.qualityos.web.api.dto;

/**
 * 上传成功后返回的受管媒体元数据（PRD-Q04 契约 §1）。
 *
 * @param mediaId 受管附件标识（{@code ^med_[0-9a-f]{16,32}$}）
 * @param mimeType 白名单 MIME
 * @param sizeBytes 原始字节数
 * @param sha256 原始字节 SHA-256
 * @param projectId 所属项目
 * @param env 所属环境
 * @param detailLevel 归一后的精细化档位
 * @param altText 归一后的替代文本（空串表示未提供）
 */
public record MediaView(
    String mediaId,
    String mimeType,
    long sizeBytes,
    String sha256,
    String projectId,
    String env,
    String detailLevel,
    String altText) {}
