package com.qualityos.core.run;

/**
 * 单次非交互运行的确定性退出码。
 *
 * <p>033 的五个取值语义不变；056 新增 {@link #PARTIAL}(3)——只在 {@code --output json2|jsonl2} 且显式给出 {@code
 * --exit-on-partial} 时返回，<b>绝不占用 {@link #INPUT_ERROR}(2)</b>。默认（不加开关）部分完成仍为 {@link
 * #COMPLETED}(0)，由脚本读结构化 {@code outcome} 判断。
 */
public enum SingleRunExitCode {
  COMPLETED(0),
  FAILED(1),
  INPUT_ERROR(2),
  /**
   * 056：部分完成（{@code MAX_ITERATIONS} / {@code REPEATED_FAILURE} 收尾），仅在 opt-in 的 {@code
   * --exit-on-partial} 下使用。
   */
  PARTIAL(3),
  /**
   * 068：指定了 JSON Schema 但模型始终没交出合规 JSON（{@code FAILED / STRUCTURED_OUTPUT_INVALID}）。
   *
   * <p>{@code 5} 此前空闲：{@code 4} 与 {@code 5} 都不与既有语义冲突，取 {@code 5} 是为了与 {@code HTTP 422}
   * 之外的脚本约定保持距离，且明显区别于「参数错误 2」与「一般失败 1」。
   */
  STRUCTURED_OUTPUT_INVALID(5),
  TIMED_OUT(124),
  CANCELLED(130);

  private final int code;

  SingleRunExitCode(int code) {
    this.code = code;
  }

  /** 进程退出码。 */
  public int code() {
    return code;
  }

  /**
   * 从运行终态派生退出码；未受理或未知状态按失败处理。
   *
   * @param status 最终运行状态
   * @return 对应退出码
   */
  public static SingleRunExitCode fromStatus(RunStatus status) {
    if (status == null) {
      return FAILED;
    }
    return switch (status) {
      case COMPLETED -> COMPLETED;
      case FAILED -> FAILED;
      case TIMED_OUT -> TIMED_OUT;
      case CANCELLED -> CANCELLED;
      default -> FAILED;
    };
  }
}
