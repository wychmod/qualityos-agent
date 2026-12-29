package com.qualityos.tool.builtin;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** 本机进程后端：argv 直传 {@link ShellProcessLauncher}，收尾钩子为空。 */
public final class LocalProcessBackend implements CommandExecutionBackend {

  private final ShellProcessLauncher launcher;

  public LocalProcessBackend(ShellProcessLauncher launcher) {
    this.launcher = launcher == null ? ShellTools.defaultLauncher() : launcher;
  }

  @Override
  public String backendName() {
    return "local";
  }

  @Override
  public LaunchedCommand launch(List<String> command, Path directory) throws IOException {
    Process process = launcher.start(command, directory);
    return new LaunchedCommand(process, () -> {});
  }
}
