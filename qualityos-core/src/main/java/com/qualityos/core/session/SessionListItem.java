package com.qualityos.core.session;

import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.security.SessionVisibility;
import java.time.Instant;

/**
 * 会话搜索结果的轻量摘要项（026 / PRD-Q02）：只带可见元数据与消息条数，不携带对话正文。
 *
 * @param id 会话标识
 * @param profileName Agent 名
 * @param channel 触发渠道
 * @param userId 渠道用户标识
 * @param status 会话状态
 * @param createdAt 创建时间
 * @param lastActiveAt 最后活跃时间（主排序键）
 * @param messageCount 历史消息条数
 * @param ownerPrincipalId 归属主体（旧行为空）
 * @param visibility 可见性
 * @param projectId 所属项目
 * @param env 所属环境
 */
public record SessionListItem(
    String id,
    String profileName,
    String channel,
    String userId,
    String status,
    Instant createdAt,
    Instant lastActiveAt,
    int messageCount,
    String ownerPrincipalId,
    SessionVisibility visibility,
    String projectId,
    String env) {

  public SessionListItem {
    projectId =
        (projectId == null || projectId.isBlank()) ? ProjectContext.DEFAULT_PROJECT_ID : projectId;
    env = (env == null || env.isBlank()) ? ProjectContext.DEFAULT_ENV : env;
  }

  /** 026 既有 10 参构造兼容。 */
  public SessionListItem(
      String id,
      String profileName,
      String channel,
      String userId,
      String status,
      Instant createdAt,
      Instant lastActiveAt,
      int messageCount,
      String ownerPrincipalId,
      SessionVisibility visibility) {
    this(
        id,
        profileName,
        channel,
        userId,
        status,
        createdAt,
        lastActiveAt,
        messageCount,
        ownerPrincipalId,
        visibility,
        ProjectContext.DEFAULT_PROJECT_ID,
        ProjectContext.DEFAULT_ENV);
  }
}
