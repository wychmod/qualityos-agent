package com.qualityos.tool.builtin;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * 命令执行后端。{@code shell} 在 {@code sandbox.enforce} 之后把 argv 交给它，不再自己构造进程。
 *
 * <p>{@code directory} 为活动任务工作区根；本地后端允许 {@code null}（沿用进程工作目录），容器后端必须拒绝。
 */
public interface CommandExecutionBackend {

  /** 持久化到工单的后端名：{@code local} / {@code docker} / {@code k8s}。 */
  String backendName();

  /**
   * 启动命令。
   *
   * @param command argv，第一项是可执行文件
   * @param directory 工作目录；容器后端用来挂载任务工作区
   * @return 进程与收尾钩子。超时或中断时先跑 {@code cleanup}，再杀进程树
   * @throws IOException 进程无法启动
   */
  LaunchedCommand launch(List<String> command, Path directory) throws IOException;

  /**
   * 一次已启动的命令。
   *
   * @param process 宿主侧进程（容器后端是 {@code docker run} 客户端）
   * @param cleanup 超时 / 取消时释放容器；{@code null} 视为空操作
   */
  record LaunchedCommand(Process process, AutoCloseable cleanup) {

    public LaunchedCommand {
      if (cleanup == null) {
        cleanup = () -> {};
      }
    }
  }
}
