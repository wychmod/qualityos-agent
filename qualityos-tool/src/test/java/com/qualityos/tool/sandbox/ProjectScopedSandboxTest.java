package com.qualityos.tool.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.provider.ToolCallRequest;
import com.qualityos.core.sandbox.WhitelistCommand;
import com.qualityos.core.sandbox.WhitelistEntry;
import com.qualityos.core.sandbox.WhitelistType;
import com.qualityos.core.tool.ToolExecutor;
import com.qualityos.core.tool.ToolResult;
import com.qualityos.tool.ToolRegistry;
import com.qualityos.tool.builtin.HttpTools;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.web.client.RestClient;

/**
 * TC-Q02-03：沙箱白名单按 (projectId, env) 硬隔离，跨环境 HttpTools 0 次真实外呼且写失败审计， 未配置环境默认
 * deny-all，WhitelistFileReadAllowance 同源隔离，半通配命令被拒绝。
 */
class ProjectScopedSandboxTest {

  @AfterEach
  void clearContext() {
    ProjectContextHolder.clear();
  }

  @Test
  @DisplayName("TC-Q02-03：(order, fat) 仅放行 fat.order.local，跨环境 HttpTools 零外呼且落审计，读权限同源隔离")
  void httpToolsFileReadAllowanceAndScopedSandboxIsolation(@TempDir Path tempDir) throws Exception {
    Instant now = Instant.now();
    Path sharedReadDir = Files.createDirectories(tempDir.resolve("shared-docs")).toAbsolutePath();
    Path fatWriteDir = Files.createDirectories(tempDir.resolve("order-fat-work")).toAbsolutePath();
    Path fatFile = Files.writeString(fatWriteDir.resolve("out.txt"), "hello");
    Path sharedFile = Files.writeString(sharedReadDir.resolve("spec.md"), "spec");

    WhitelistPolicy policy =
        WhitelistPolicy.fromEntries(
            List.of(
                new WhitelistEntry(
                    1L,
                    WhitelistType.HTTP_DOMAIN,
                    "fat.order.local",
                    "order fat",
                    now,
                    now,
                    "order",
                    "fat"),
                new WhitelistEntry(
                    2L,
                    WhitelistType.HTTP_DOMAIN,
                    "uat.order.local",
                    "order uat",
                    now,
                    now,
                    "order",
                    "uat"),
                new WhitelistEntry(
                    3L,
                    WhitelistType.FILE_PATH,
                    sharedReadDir.toString(),
                    "global read baseline",
                    now,
                    now,
                    "*",
                    "*"),
                new WhitelistEntry(
                    4L,
                    WhitelistType.FILE_PATH,
                    fatWriteDir.toString(),
                    "order fat write",
                    now,
                    now,
                    "order",
                    "fat")));
    WhitelistSandbox sandbox = WhitelistSandbox.withPolicy(policy);
    WhitelistFileReadAllowance readAllowance = new WhitelistFileReadAllowance(sandbox);

    // 真实 HttpTools + Mock RestClient + ToolExecutor 审计校验
    RestClient restClient = Mockito.mock(RestClient.class);
    HttpTools httpTools = new HttpTools(sandbox, restClient);
    ToolRegistry registry = new ToolRegistry();
    registry.registerAnnotated(httpTools);
    List<String> auditedFailures = new ArrayList<>();
    ToolExecutor executor =
        new ToolExecutor(
            registry,
            (sessionId, toolName, input, output, success, errorMessage, durationMs) -> {
              if (!success) {
                auditedFailures.add(toolName + ":" + errorMessage);
              }
            });

    try (ProjectContextHolder.Scope ignored =
        ProjectContextHolder.open(new ProjectContext("order", "fat"))) {
      assertThatCode(
              () ->
                  sandbox.enforce(
                      new SandboxAction(ActionType.HTTP_REQUEST, "https://fat.order.local/ping")))
          .doesNotThrowAnyException();

      // 通过 ToolExecutor 调用真实 http_get 访问 uat.order.local：0 次外呼 + 失败审计落盘
      ToolResult deniedHttp =
          executor.execute(
              "s1",
              new ToolCallRequest(
                  "tc-http-1", "http_get", "{\"url\":\"https://uat.order.local/ping\"}"));
      assertThat(deniedHttp.success()).isFalse();
      Mockito.verifyNoInteractions(restClient);
      assertThat(auditedFailures).hasSize(1);
      assertThat(auditedFailures.get(0)).contains("http_get");

      // 全局基线在非 local 环境仅放行只读，不允许写
      assertThatCode(
              () -> sandbox.enforce(new SandboxAction(ActionType.FILE_READ, sharedFile.toString())))
          .doesNotThrowAnyException();
      assertThatThrownBy(
              () ->
                  sandbox.enforce(new SandboxAction(ActionType.FILE_WRITE, sharedFile.toString())))
          .isInstanceOf(SandboxViolationException.class);
      assertThatCode(
              () -> sandbox.enforce(new SandboxAction(ActionType.FILE_WRITE, fatFile.toString())))
          .doesNotThrowAnyException();

      // WhitelistFileReadAllowance 与 WhitelistSandbox 零策略分叉（允许 order/fat 专属目录）
      assertThat(readAllowance.isReadAllowed(fatFile)).isTrue();
      assertThat(readAllowance.isReadAllowed(sharedFile)).isTrue();
    }

    // 未配置任何规则的 (payment, fat) 默认 deny-all
    try (ProjectContextHolder.Scope ignored =
        ProjectContextHolder.open(new ProjectContext("payment", "fat"))) {
      assertThatThrownBy(
              () ->
                  sandbox.enforce(
                      new SandboxAction(ActionType.HTTP_REQUEST, "https://fat.order.local/ping")))
          .isInstanceOf(SandboxViolationException.class);
      assertThatThrownBy(
              () -> sandbox.enforce(new SandboxAction(ActionType.FILE_WRITE, fatFile.toString())))
          .isInstanceOf(SandboxViolationException.class);
      assertThat(readAllowance.isReadAllowed(fatFile)).isFalse();
      assertThat(readAllowance.isReadAllowed(sharedFile)).isTrue();
    }
  }

  @Test
  @DisplayName("WhitelistCommand 拒绝半通配作用域（如 order/* 或 */fat），防止写入不可匹配的死规则")
  void whitelistCommandRejectsPartialWildcard() {
    assertThatThrownBy(
            () ->
                new WhitelistCommand(
                    WhitelistType.HTTP_DOMAIN, "a.example.com", "partial", "order", "*"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new WhitelistCommand(
                    WhitelistType.HTTP_DOMAIN, "a.example.com", "partial", "*", "fat"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatCode(
            () ->
                new WhitelistCommand(
                    WhitelistType.HTTP_DOMAIN, "a.example.com", "global", "*", "*"))
        .doesNotThrowAnyException();
  }
}
