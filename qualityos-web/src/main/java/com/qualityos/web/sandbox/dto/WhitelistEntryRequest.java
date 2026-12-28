package com.qualityos.web.sandbox.dto;

import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.sandbox.WhitelistType;

/**
 * 新增白名单条目的请求体（PRD-Q02 支持可选 projectId / env 作用域，缺省全局基线 * / *）。
 *
 * @param type 类型（必填）
 * @param value 原始输入值（必填，由服务层归一）
 * @param description 可选说明
 * @param projectId 可选项目标识（缺省 {@code *}）
 * @param env 可选环境标识（缺省 {@code *}）
 */
public record WhitelistEntryRequest(
    WhitelistType type, String value, String description, String projectId, String env) {

  /** 067 前既有 3 参构造。 */
  public WhitelistEntryRequest(WhitelistType type, String value, String description) {
    this(type, value, description, ProjectContext.WILDCARD, ProjectContext.WILDCARD);
  }
}
