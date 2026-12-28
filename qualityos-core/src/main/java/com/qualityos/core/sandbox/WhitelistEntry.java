package com.qualityos.core.sandbox;

import com.qualityos.core.project.ProjectContext;
import java.time.Instant;

/**
 * 一条已生效的白名单条目（只读）。
 *
 * <p>{@code value} 恒为**归一后**的形态——它同时是存储形态、唯一性判重形态与 API 返回形态。
 *
 * @param id 条目标识（API 路径参数）
 * @param type 类型；创建后不可变
 * @param value 归一后的值
 * @param description 运营方说明，可为 null
 * @param createdAt 创建时刻
 * @param updatedAt 最近更新时刻
 * @param projectId 所属项目标识（{@code *} 表示全局基线）
 * @param env 所属环境标识（{@code *} 表示全局基线）
 */
public record WhitelistEntry(
    long id,
    WhitelistType type,
    String value,
    String description,
    Instant createdAt,
    Instant updatedAt,
    String projectId,
    String env) {

  public WhitelistEntry {
    projectId = ProjectContext.validateScopeOrWildcard("projectId", projectId);
    env = ProjectContext.validateScopeOrWildcard("env", env);
  }

  /** 067 前既有 6 参构造：默认归属全局基线（* / *）。 */
  public WhitelistEntry(
      long id,
      WhitelistType type,
      String value,
      String description,
      Instant createdAt,
      Instant updatedAt) {
    this(
        id,
        type,
        value,
        description,
        createdAt,
        updatedAt,
        ProjectContext.WILDCARD,
        ProjectContext.WILDCARD);
  }
}
