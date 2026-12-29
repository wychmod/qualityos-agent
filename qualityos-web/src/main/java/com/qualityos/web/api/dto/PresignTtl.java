package com.qualityos.web.api.dto;

import java.time.Duration;

/**
 * 预签名下载链接的有效期载体（PRD-Q05 / FR-006）。
 *
 * <p>放在 web 的 DTO 包而不是直接注入 boot 的配置记录：web 被 boot 依赖，反向 import boot 的类会让 「web 可以单独测试」不再成立。装配根负责把
 * {@code qualityos.evidence.s3.presign-ttl-seconds} 折算成这个 Bean。
 *
 * @param ttl 有效期
 */
public record PresignTtl(Duration ttl) {}
