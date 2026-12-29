package com.qualityos.core.delegation;

import java.util.concurrent.atomic.AtomicReference;

/**
 * 当前进程选定的命令执行后端名称。
 *
 * <p>core 不依赖 tool 模块：boot 在创建 {@code CommandExecutionBackend} 时调用 {@link #bind}。未绑定时保持 {@code
 * local}，既有测试零行为变化。
 */
public final class ExecutionBackendBinding {

  private static final AtomicReference<String> CURRENT = new AtomicReference<>("local");

  private ExecutionBackendBinding() {}

  /** 当前后端名；空白回落 {@code local}。 */
  public static String current() {
    String value = CURRENT.get();
    if (value == null || value.isBlank()) {
      return "local";
    }
    return value;
  }

  /** 绑定后端名。空白等价于 {@code local}。 */
  public static void bind(String backend) {
    if (backend == null || backend.isBlank()) {
      CURRENT.set("local");
      return;
    }
    CURRENT.set(backend);
  }
}
