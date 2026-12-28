package com.qualityos.tool.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.profile.ProfileContext;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.provider.ToolCallRequest;
import com.qualityos.core.tool.QualityTool;
import com.qualityos.core.tool.SessionToolDiscoveryState;
import com.qualityos.core.tool.ToolAuthorizationService;
import com.qualityos.core.tool.ToolExecutor;
import com.qualityos.core.tool.ToolGrant;
import com.qualityos.core.tool.ToolResult;
import com.qualityos.core.trace.TraceContext;
import com.qualityos.tool.ToolRegistry;
import com.qualityos.tool.builtin.DiscoveryTools;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * TC-Q02-04：MCP 服务按 (projectId, env) 可见性隔离，DiscoveryTools 发现隔离、ToolExecutor 无授权服务仍强拦截、
 * unregisterServerTools 加锁移除、McpConfigLoader YAML 解析作用域字段。
 */
class ProjectScopedMcpIsolationTest {

  @AfterEach
  void clearContext() {
    ProjectContextHolder.clear();
    ProfileContext.restore(null);
  }

  @Test
  @DisplayName("TC-Q02-04：(payment, fat) MCP 工具在 (order, fat) 中不可见、discover_tools 不命中且强行调用 DENIED")
  void mcpToolsIsolatedAcrossRegistryDiscoveryAndExecutor() {
    ToolRegistry registry = new ToolRegistry();
    AtomicInteger paymentExecutions = new AtomicInteger();
    QualityTool paymentTool = stubTool("pay_charge", paymentExecutions);
    QualityTool sharedTool = stubTool("shared_ping", new AtomicInteger());

    registry.registerMcpTools("payment-mcp", List.of(paymentTool), "payment", "fat");
    registry.registerMcpTools("shared-mcp", List.of(sharedTool), "*", "*");

    Profile profile =
        new Profile(
            "qa-agent",
            "qa",
            new Profile.Identity("QA", "test"),
            new Profile.ProviderRef("mock", "mock-model", 0.0),
            List.of("shared_ping"),
            List.of("payment-mcp", "shared-mcp"),
            List.of(),
            List.of(),
            List.of(),
            new Profile.Settings(10, 20),
            Profile.ToolDiscoveryConfig.enabled(List.of("pay_charge")));

    ToolAuthorizationService authz =
        new ToolAuthorizationService.ToolAuthorizationServiceImpl(registry);
    ToolGrant grant = ToolGrant.fromProfile(profile);
    SessionToolDiscoveryState discoveryState = new SessionToolDiscoveryState();
    DiscoveryTools discoveryTools = new DiscoveryTools(authz, discoveryState);
    ToolExecutor executor =
        new ToolExecutor(registry, (s, t, in, out, ok, err, d) -> {}, null, authz);
    // 纵深防御：即使 authorizationService 为 null，ToolExecutor 仍拦截跨项目 MCP 工具
    ToolExecutor noAuthzExecutor = new ToolExecutor(registry, (s, t, in, out, ok, err, d) -> {});

    // 在 (order, fat) 下：仅可见 shared_ping，真实 discover_tools 查不到 pay_charge，强行执行返回 DENIED
    try (TraceContext.Scope trace = TraceContext.openRoot("test");
        ProjectContextHolder.Scope ignored =
            ProjectContextHolder.open(new ProjectContext("order", "fat"))) {
      TraceContext.attachBusiness("s1", "qa-agent", "test");
      ProfileContext.replace(profile);
      assertThat(registry.toolsFor(profile))
          .extracting(QualityTool::getName)
          .containsExactly("shared_ping");
      assertThat(authz.discoverableTools(profile, grant)).isEmpty();
      assertThat(discoveryTools.discoverTools("pay", 10)).contains("未找到");
      assertThat(discoveryState.discoveredTools("s1")).isEmpty();

      ToolResult denied = executor.execute("s1", new ToolCallRequest("tc-1", "pay_charge", "{}"));
      assertThat(denied.success()).isFalse();
      assertThat(denied.errorMessage()).contains("[DENIED:PROJECT_SCOPE_DENIED]");

      ToolResult deniedNoAuthz =
          noAuthzExecutor.execute("s1", new ToolCallRequest("tc-1b", "pay_charge", "{}"));
      assertThat(deniedNoAuthz.success()).isFalse();
      assertThat(deniedNoAuthz.errorMessage()).contains("[DENIED:PROJECT_SCOPE_DENIED]");
      assertThat(paymentExecutions.get()).isZero();
    }

    // 切到 (payment, fat) 后：真实 discover_tools 命中 pay_charge 且执行成功
    try (TraceContext.Scope trace = TraceContext.openRoot("test");
        ProjectContextHolder.Scope ignored =
            ProjectContextHolder.open(new ProjectContext("payment", "fat"))) {
      TraceContext.attachBusiness("s2", "qa-agent", "test");
      ProfileContext.replace(profile);
      assertThat(discoveryTools.discoverTools("pay", 10)).contains("pay_charge");
      assertThat(discoveryState.discoveredTools("s2")).contains("pay_charge");

      ToolResult allowed = executor.execute("s2", new ToolCallRequest("tc-2", "pay_charge", "{}"));
      assertThat(allowed.success()).isTrue();
      assertThat(paymentExecutions.get()).isEqualTo(1);
    }

    // 注销服务后工具彻底移除，不残留跨项目可见项
    registry.unregisterServerTools("payment-mcp");
    assertThat(registry.contains("pay_charge")).isFalse();
  }

  @Test
  @DisplayName("McpConfigLoader 解析 mcp_servers.yaml 中的 project_id 与 target_env")
  void mcpConfigLoaderParsesProjectAndTargetEnv(@TempDir Path tempDir) throws Exception {
    Path yaml = tempDir.resolve("mcp_servers.yaml");
    Files.writeString(
        yaml,
        """
        servers:
          - name: pay-mcp
            transport: stdio
            command: echo ok
            project_id: payment
            target_env: fat
          - name: shared-mcp
            transport: stdio
            command: echo shared
        """);
    List<McpServerConfig> configs = new McpConfigLoader(yaml).load();
    assertThat(configs).hasSize(2);
    assertThat(configs.get(0).projectId()).isEqualTo("payment");
    assertThat(configs.get(0).targetEnv()).isEqualTo("fat");
    assertThat(configs.get(1).projectId()).isEqualTo("*");
    assertThat(configs.get(1).targetEnv()).isEqualTo("*");
  }

  private static QualityTool stubTool(String name, AtomicInteger counter) {
    return new QualityTool() {
      @Override
      public String getName() {
        return name;
      }

      @Override
      public String getDescription() {
        return name;
      }

      @Override
      public String getInputSchema() {
        return "{\"type\":\"object\",\"properties\":{}}";
      }

      @Override
      public ToolResult execute(JsonNode input) {
        counter.incrementAndGet();
        return ToolResult.success("ok:" + name);
      }
    };
  }
}
