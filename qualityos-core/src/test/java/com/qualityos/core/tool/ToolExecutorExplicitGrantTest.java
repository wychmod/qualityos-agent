package com.qualityos.core.tool;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.profile.ProfileContext;
import com.qualityos.core.provider.ToolCallRequest;
import com.qualityos.core.run.RunContext;
import com.qualityos.core.security.SensitiveDataSanitizer;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** D3：无 Profile 时显式受限 ToolGrant 仍强制生效，不再因为 Profile 为空而直接放行。 */
class ToolExecutorExplicitGrantTest {

  private final AtomicInteger invocations = new AtomicInteger();

  @AfterEach
  void clearContext() {
    ProfileContext.clear();
    RunContext.open(null).close();
  }

  @Test
  @DisplayName("无 Profile + RunContext 受限授权：授权内工具放行并带 runId 审计上下文")
  void explicitGrantAllowsOnlyListedTool() {
    ToolExecutor executor = executor();
    RunContext context = context("wfr-tool-1");
    context.toolGrant(new ToolGrant(Set.of("shell"), Set.of(), Set.of(), Set.of()));

    ToolResult allowed;
    try (RunContext.Scope ignored = RunContext.open(context)) {
      allowed = executor.execute("wf-session", call("shell"));
      assertThat(RunContext.current().runId()).isEqualTo("wfr-tool-1");
    }
    assertThat(allowed.success()).isTrue();
    assertThat(invocations.get()).isEqualTo(1);
  }

  @Test
  @DisplayName("无 Profile + 授权不含工具：拒绝 RUN_GRANT_DENIED 且不执行工具")
  void explicitGrantDeniesMissingTool() {
    ToolExecutor executor = executor();
    RunContext context = context("wfr-tool-2");
    context.toolGrant(new ToolGrant(Set.of("other"), Set.of(), Set.of(), Set.of()));

    ToolResult denied;
    try (RunContext.Scope ignored = RunContext.open(context)) {
      denied = executor.execute("wf-session", call("shell"));
    }
    assertThat(denied.success()).isFalse();
    assertThat(denied.errorMessage()).contains("RUN_GRANT_DENIED");
    assertThat(invocations.get()).isZero();
  }

  @Test
  @DisplayName("无 Profile + 运行级授权与 grantOverride 求交：override 只能进一步收窄")
  void grantOverrideNarrowsRunContextGrantWithoutProfile() {
    ToolExecutor executor = executor();
    RunContext context = context("wfr-tool-3");
    context.toolGrant(new ToolGrant(Set.of("shell"), Set.of(), Set.of(), Set.of()));

    ToolResult denied;
    try (RunContext.Scope ignored = RunContext.open(context)) {
      denied =
          executor.execute(
              "wf-session",
              call("shell"),
              new ToolGrant(Set.of("other"), Set.of(), Set.of(), Set.of()));
    }

    assertThat(denied.success()).isFalse();
    assertThat(denied.errorMessage()).contains("RUN_GRANT_DENIED");
    assertThat(invocations.get()).isZero();
  }

  private ToolExecutor executor() {
    ToolCatalog catalog =
        new ToolCatalog() {
          @Override
          public List<QualityTool> toolsFor(Profile profile) {
            return List.of(tool());
          }

          @Override
          public QualityTool find(String name) {
            return "shell".equals(name) || "other".equals(name) ? tool() : null;
          }
        };
    return new ToolExecutor(
        catalog,
        (sessionId, toolName, inputJson, resultJson, success, errorMessage, durationMs) -> {},
        new SensitiveDataSanitizer(List.of()),
        new ToolAuthorizationService.ToolAuthorizationServiceImpl(catalog));
  }

  private QualityTool tool() {
    return new QualityTool() {
      @Override
      public String getName() {
        return "shell";
      }

      @Override
      public String getDescription() {
        return "shell";
      }

      @Override
      public String getInputSchema() {
        return "{}";
      }

      @Override
      public ToolResult execute(JsonNode input) {
        invocations.incrementAndGet();
        return ToolResult.success("{\"ok\":true}");
      }
    };
  }

  private static RunContext context(String runId) {
    return new RunContext(runId, null, "wf-session", "workflow", null, null, null, null);
  }

  private static ToolCallRequest call(String toolName) {
    return new ToolCallRequest("call-1", toolName, "{}");
  }
}
