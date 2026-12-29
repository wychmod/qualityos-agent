package com.qualityos.tool.builtin;

/** 容器沙箱拒绝执行。错误码稳定，调用方据此区分镜像、工作区与守护进程故障。 */
public class ContainerSandboxException extends RuntimeException {

  /** 守护进程不可用、网络名非法，或尚未实现的后端。 */
  public static final String SANDBOX_BACKEND_UNAVAILABLE = "SANDBOX_BACKEND_UNAVAILABLE";

  /** 镜像不在白名单，或未通过镜像名正则。 */
  public static final String IMAGE_NOT_ALLOWED = "IMAGE_NOT_ALLOWED";

  /** 工作目录缺失、无法解析，或落在禁止挂载的路径上。 */
  public static final String WORKDIR_OUTSIDE_TASK_WORKSPACE = "WORKDIR_OUTSIDE_TASK_WORKSPACE";

  private final String errorCode;

  public ContainerSandboxException(String errorCode, String message) {
    super(message);
    this.errorCode = errorCode;
  }

  public String errorCode() {
    return errorCode;
  }
}
