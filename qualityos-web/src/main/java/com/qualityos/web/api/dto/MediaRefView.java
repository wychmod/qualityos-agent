package com.qualityos.web.api.dto;

/**
 * 会话消息里的一条受管附件引用（PRD-Q04）：只有轻量元数据，前端据此调 {@code GET /api/v1/media/{mediaId}} 取缩略图。
 *
 * @param mediaId 受管附件标识
 * @param mimeType 白名单 MIME
 * @param sizeBytes 原始字节数
 * @param altText 替代文本（空串表示未提供）
 */
public record MediaRefView(String mediaId, String mimeType, long sizeBytes, String altText) {}
