package com.qualityos.tool.mcp;

/** {@code qos-agent mcp verify} 的退出码。 */
public enum McpVerifyExitCode {
  PASS(0),
  FAIL(1),
  INPUT_ERROR(2),
  CONNECT_ERROR(3);

  private final int code;

  McpVerifyExitCode(int code) {
    this.code = code;
  }

  public int code() {
    return code;
  }
}
