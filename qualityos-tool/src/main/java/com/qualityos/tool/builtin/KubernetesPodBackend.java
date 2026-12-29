package com.qualityos.tool.builtin;

import java.nio.file.Path;
import java.util.List;

/** Kubernetes 后端占位。任何启动都失败关闭，绝不回落到宿主进程。 */
public final class KubernetesPodBackend implements CommandExecutionBackend {

  @Override
  public String backendName() {
    return "k8s";
  }

  @Override
  public LaunchedCommand launch(List<String> command, Path directory) {
    throw new ContainerSandboxException(
        ContainerSandboxException.SANDBOX_BACKEND_UNAVAILABLE, "k8s 沙箱后端尚未实现，已拒绝执行");
  }
}
