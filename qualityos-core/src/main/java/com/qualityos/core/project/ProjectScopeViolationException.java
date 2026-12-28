package com.qualityos.core.project;

/**
 * 项目或环境作用域校验失败或越权异常（PRD-Q02）。
 *
 * <p>由入口校验器（HTTP Filter / Controller / CLI 阶段 A）与授权门禁统一抛出：参数格式非法或缺失对应 HTTP 400，令牌无权访问目标项目或环境对应 HTTP
 * 403。
 */
public class ProjectScopeViolationException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  public static final int STATUS_BAD_REQUEST = 400;
  public static final int STATUS_FORBIDDEN = 403;

  private final int httpStatus;
  private final String reasonCode;

  public ProjectScopeViolationException(int httpStatus, String reasonCode, String message) {
    super(message);
    this.httpStatus = httpStatus;
    this.reasonCode = reasonCode;
  }

  public static ProjectScopeViolationException badRequest(String reasonCode, String message) {
    return new ProjectScopeViolationException(STATUS_BAD_REQUEST, reasonCode, message);
  }

  public static ProjectScopeViolationException forbidden(String reasonCode, String message) {
    return new ProjectScopeViolationException(STATUS_FORBIDDEN, reasonCode, message);
  }

  public int httpStatus() {
    return httpStatus;
  }

  public String reasonCode() {
    return reasonCode;
  }
}
