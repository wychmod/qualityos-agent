package com.qualityos.tool.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.mcp.CredentialResolver;
import com.qualityos.core.mcp.EnvAndPropertyCredentialResolver;
import com.qualityos.core.mcp.McpServerDefinition;
import com.qualityos.core.mcp.McpServerSource;
import com.qualityos.core.mcp.McpServerStatus;
import com.qualityos.core.mcp.McpStatusSnapshot;
import com.qualityos.core.mcp.McpTransportType;
import com.qualityos.core.security.SensitiveDataSanitizer;
import com.qualityos.tool.ToolRegistry;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 验证远端 Streamable HTTP MCP 自定义请求头（headers）解析、校验与出站透传。 */
class McpCustomHeadersTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final int STATUS_OK = 200;
  private static final int STATUS_ACCEPTED = 202;
  private static final int STATUS_METHOD_NOT_ALLOWED = 405;
  private static final String AUTH_SECRET = "ghp_fake_pat_for_header_test_123";
  private static final String EXTRA_SECRET = "tenant-secret-token-456";

  private static final String INITIALIZE_RESULT =
      "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{\"tools\":{\"listChanged\":false}},"
          + "\"serverInfo\":{\"name\":\"github-stub\",\"version\":\"1.0.0\"}}";
  private static final String TOOLS_LIST_RESULT =
      "{\"tools\":[{\"name\":\"git.get_pull_request\",\"description\":\"读取 PR\","
          + "\"inputSchema\":{\"type\":\"object\"}}]}";

  @TempDir Path dir;

  private final Map<String, String> capturedHeaders = new ConcurrentHashMap<>();
  private HttpServer server;

  @BeforeEach
  void startServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/mcp", this::handle);
    server.start();
  }

  @AfterEach
  void stopServer() {
    if (server != null) {
      server.stop(0);
    }
  }

  @Test
  @DisplayName("github-readonly-mcp.yaml 模板正确解析 X-MCP-Readonly 与 X-MCP-Toolsets 自定义请求头")
  void loadsGithubReadonlyTemplateWithCustomHeaders() {
    Path template = resolveGithubTemplatePath();
    List<McpServerConfig> configs = new McpConfigLoader(template).load();

    assertThat(configs).hasSize(1);
    McpServerConfig github = configs.get(0);
    assertThat(github.name()).isEqualTo("github-readonly");
    assertThat(github.transport()).isEqualTo("streamable_http");
    assertThat(github.headers())
        .containsEntry("X-MCP-Readonly", "true")
        .containsEntry("X-MCP-Toolsets", "repos,pull_requests,actions");
  }

  @Test
  @DisplayName("McpServerDefinition 拒绝受保护逐跳头（Host）与含 CRLF 注入的头值")
  void rejectsForbiddenHeadersAndCrlfInjection() {
    Instant now = Instant.now();
    assertThatThrownBy(
            () ->
                new McpServerDefinition(
                    "bad-host",
                    McpTransportType.STREAMABLE_HTTP,
                    true,
                    null,
                    Map.of(),
                    "https://api.githubcopilot.com/mcp/",
                    null,
                    null,
                    null,
                    10_000,
                    30_000,
                    McpServerSource.YAML_FILE,
                    "yaml",
                    now,
                    now,
                    "*",
                    "*",
                    Map.of("Host", "evil.example.com")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Host");

    assertThatThrownBy(
            () ->
                new McpServerDefinition(
                    "bad-crlf",
                    McpTransportType.STREAMABLE_HTTP,
                    true,
                    null,
                    Map.of(),
                    "https://api.githubcopilot.com/mcp/",
                    null,
                    null,
                    null,
                    10_000,
                    30_000,
                    McpServerSource.YAML_FILE,
                    "yaml",
                    now,
                    now,
                    "*",
                    "*",
                    Map.of("X-MCP-Readonly", "true\r\nX-Injected: yes")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("换行");
  }

  @Test
  @DisplayName("远端 Streamable HTTP 握手时透传静态头、瞬时解析 env: 头，且不覆盖主认证头")
  void sendsStaticAndEnvResolvedCustomHeadersOverStreamableHttp() throws IOException {
    String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
    Path yaml = dir.resolve("mcp_servers.yaml");
    Files.writeString(
        yaml,
        "servers:\n"
            + "  - name: github-readonly\n"
            + "    transport: streamable_http\n"
            + "    url: "
            + url
            + "\n"
            + "    credential_ref: env:GITHUB_MCP_PAT\n"
            + "    auth_header: Authorization\n"
            + "    auth_scheme: Bearer\n"
            + "    headers:\n"
            + "      X-MCP-Readonly: \"true\"\n"
            + "      X-MCP-Toolsets: \"repos,pull_requests\"\n"
            + "      X-Tenant-Token: \"env:TENANT_SECRET\"\n"
            + "      Authorization: \"Bearer should-be-ignored\"\n",
        StandardCharsets.UTF_8);

    Map<String, String> envMap =
        Map.of("GITHUB_MCP_PAT", AUTH_SECRET, "TENANT_SECRET", EXTRA_SECRET);
    CredentialResolver resolver = new EnvAndPropertyCredentialResolver(envMap::get, Map.of());
    SensitiveDataSanitizer sanitizer = new SensitiveDataSanitizer(List.of());
    ToolRegistry registry = new ToolRegistry();
    McpClientService service =
        new McpClientService(
            new McpConfigLoader(yaml),
            McpClientService::defaultStdioClient,
            registry,
            null,
            resolver,
            new McpFailureSummarizer(sanitizer),
            sanitizer,
            new McpClientService.HttpClientStreamableHttpTransportFactory(),
            Clock.systemUTC(),
            targetUrl -> {});
    try {
      service.connectAll(registry);

      List<McpStatusSnapshot> statuses = service.listStatuses();
      assertThat(statuses).hasSize(1);
      assertThat(statuses.get(0).status()).isEqualTo(McpServerStatus.AVAILABLE);
      assertThat(capturedHeaders)
          .containsEntry("X-MCP-Readonly", "true")
          .containsEntry("X-MCP-Toolsets", "repos,pull_requests")
          .containsEntry("X-Tenant-Token", EXTRA_SECRET)
          .containsEntry("Authorization", "Bearer " + AUTH_SECRET);
    } finally {
      service.disconnectServer("github-readonly");
    }
  }

  private void handle(HttpExchange exchange) throws IOException {
    if (!"POST".equals(exchange.getRequestMethod())) {
      exchange.sendResponseHeaders(STATUS_METHOD_NOT_ALLOWED, -1);
      exchange.close();
      return;
    }
    captureHeader(exchange, "X-MCP-Readonly");
    captureHeader(exchange, "X-MCP-Toolsets");
    captureHeader(exchange, "X-Tenant-Token");
    captureHeader(exchange, "Authorization");

    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    JsonNode request = MAPPER.readTree(body);
    if (!request.has("id")) {
      exchange.sendResponseHeaders(STATUS_ACCEPTED, -1);
      exchange.close();
      return;
    }
    String method = request.path("method").asText();
    String result = "initialize".equals(method) ? INITIALIZE_RESULT : TOOLS_LIST_RESULT;
    byte[] bytes =
        ("{\"jsonrpc\":\"2.0\",\"id\":" + request.get("id") + ",\"result\":" + result + "}")
            .getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(STATUS_OK, bytes.length);
    exchange.getResponseBody().write(bytes);
    exchange.close();
  }

  private void captureHeader(HttpExchange exchange, String name) {
    String value = exchange.getRequestHeaders().getFirst(name);
    if (value != null) {
      capturedHeaders.put(name, value);
    }
  }

  private static Path resolveGithubTemplatePath() {
    Path fromModule = Path.of("..", "examples", "mcp-templates", "github-readonly-mcp.yaml");
    if (Files.isRegularFile(fromModule)) {
      return fromModule;
    }
    return Path.of("examples", "mcp-templates", "github-readonly-mcp.yaml");
  }
}
