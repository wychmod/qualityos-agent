package com.qualityos.tool.sandbox;

import com.qualityos.core.terminal.FilePathReadAllowance;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.nio.file.Path;

/**
 * 文件只读白名单判定（026 / PRD-Q02）：直接委派 {@link WhitelistSandbox#enforce} 的 {@code FILE_READ} 判定，与工具执行时的
 * 项目/环境作用域路径校验零策略分叉。
 *
 * <p>任何异常或无法解析的路径一律拒绝（fail-closed）。
 */
public final class WhitelistFileReadAllowance implements FilePathReadAllowance {

  private final WhitelistSandbox sandbox;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：WhitelistSandbox 是注入的协作者，本类只调用其只读校验，不暴露也不修改它。")
  public WhitelistFileReadAllowance(WhitelistSandbox sandbox) {
    this.sandbox = sandbox;
  }

  @Override
  public boolean isReadAllowed(Path absolutePath) {
    if (absolutePath == null || sandbox == null) {
      return false;
    }
    try {
      sandbox.enforce(
          new SandboxAction(
              ActionType.FILE_READ, absolutePath.toAbsolutePath().normalize().toString()));
      return true;
    } catch (SandboxViolationException denied) {
      return false;
    } catch (RuntimeException invalid) {
      return false;
    }
  }
}
