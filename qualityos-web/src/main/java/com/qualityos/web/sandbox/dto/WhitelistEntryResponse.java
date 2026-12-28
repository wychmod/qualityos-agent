package com.qualityos.web.sandbox.dto;

import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.sandbox.WhitelistEntry;
import com.qualityos.core.sandbox.WhitelistType;
import java.time.Instant;

/** 白名单条目的响应体（对外契约，PRD-Q02 新增 projectId / env 作用域字段）。 */
public record WhitelistEntryResponse(
    long id,
    WhitelistType type,
    String value,
    String description,
    Instant createdAt,
    Instant updatedAt,
    String projectId,
    String env) {

  public WhitelistEntryResponse(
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

  public static WhitelistEntryResponse from(WhitelistEntry entry) {
    return new WhitelistEntryResponse(
        entry.id(),
        entry.type(),
        entry.value(),
        entry.description(),
        entry.createdAt(),
        entry.updatedAt(),
        entry.projectId(),
        entry.env());
  }
}
