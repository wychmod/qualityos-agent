package com.qualityos.tool.mcp;

import java.util.List;

/** {@code mcp verify} 的机器可读报告。没有违规时状态为 PASS。 */
public record McpContractReport(
    String serverName, String status, List<McpContractViolation> violations) {

  public McpContractReport {
    violations = violations == null ? List.of() : List.copyOf(violations);
    if (status == null || status.isBlank()) {
      status = violations.isEmpty() ? "PASS" : "FAIL";
    }
  }

  public int exitCode() {
    return violations.isEmpty() ? McpVerifyExitCode.PASS.code() : McpVerifyExitCode.FAIL.code();
  }
}
