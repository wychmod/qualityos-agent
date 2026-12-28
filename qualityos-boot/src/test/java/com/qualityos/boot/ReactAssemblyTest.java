package com.qualityos.boot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.when;

import com.qualityos.cli.QualityOsRuntime;
import com.qualityos.core.agent.AgentService;
import com.qualityos.core.context.ContextLoader;
import com.qualityos.core.memory.MemoryProvider;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.prompt.PromptBuilder;
import com.qualityos.core.provider.ProviderRequest;
import com.qualityos.core.provider.ProviderResponse;
import com.qualityos.core.provider.ProviderService;
import com.qualityos.core.provider.ToolCallRequest;
import com.qualityos.core.react.ReActLoop;
import com.qualityos.core.run.CancellationToken;
import com.qualityos.core.session.Session;
import com.qualityos.core.session.SessionStore;
import com.qualityos.core.tool.ToolCatalog;
import com.qualityos.core.tool.ToolExecutor;
import com.qualityos.core.tool.ToolInvocationAuditor;
import com.qualityos.memory.MemoryScope;
import com.qualityos.memory.MemoryService;
import com.qualityos.memory.MemoryServiceImpl;
import com.qualityos.storage.JpaSessionManager;
import com.qualityos.storage.JpaToolInvocationAuditor;
import com.qualityos.storage.ToolInvocation;
import com.qualityos.storage.ToolInvocationRepository;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * ReAct 装配层验收（零 key）：空 providers 清单下上下文可升起、九个运行时 bean 齐备、内置工具注册表接通、长期记忆经 PromptBuilder 进入本轮上下文（22
 * 节），并以脚本化 Provider 驱动一轮端到端（真循环 + 真审计落库）。数据源与记忆工作区均指向临时目录，避免污染仓库（真 Flyway 建表随之验证 V2 与 V4）。
 */
@SpringBootTest(classes = QualityOsRuntime.class)
class ReactAssemblyTest {

  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath();
  private static final String WORKSPACE_DIR = tempWorkspacePath();

  @DynamicPropertySource
  static void overrideDatasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add("workspace.root", () -> WORKSPACE_DIR);
    // 24 节起默认 deny-all：成功读文件用例必须让文件落在显式白名单内
    registry.add("file.allowed_paths[0]", () -> WORKSPACE_DIR);
  }

  private static String tempDbPath() {
    try {
      Path path = Files.createTempFile("qualityos-react-assembly-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String tempWorkspacePath() {
    try {
      Path path = Files.createTempDirectory("qualityos-react-workspace-");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Autowired private ToolInvocationAuditor toolInvocationAuditor;
  @Autowired private SessionStore sessionStore;
  @Autowired private ToolCatalog toolCatalog;
  @Autowired private MemoryProvider memoryProvider;
  @Autowired private MemoryService memoryService;
  @Autowired private ContextLoader contextLoader;
  @Autowired private PromptBuilder promptBuilder;
  @Autowired private ToolExecutor toolExecutor;
  @Autowired private ReActLoop reActLoop;
  @Autowired private AgentService agentService;
  @Autowired private ProfileRegistry profileRegistry;
  @Autowired private ToolInvocationRepository toolInvocationRepository;

  /** 替换真 Provider（零 key 下无可用 ChatModel），以脚本化响应驱动一轮端到端。 */
  @MockitoBean private ProviderService providerService;

  @Test
  @DisplayName("装配_零key可升起且九个bean齐备")
  void contextLoads_withReActBeans() {
    assertThat(toolInvocationAuditor).isInstanceOf(JpaToolInvocationAuditor.class);
    assertThat(sessionStore).isInstanceOf(JpaSessionManager.class);
    assertThat(toolCatalog).isNotNull();
    assertThat(memoryProvider).isNotNull();
    assertThat(contextLoader).isNotNull();
    assertThat(promptBuilder).isNotNull();
    assertThat(toolExecutor).isNotNull();
    assertThat(reActLoop).isNotNull();
    assertThat(agentService).isNotNull();
  }

  @Test
  @DisplayName("装配_工具注册表接通且记忆Provider落在MemoryService")
  void toolRegistryWired_memoryProviderWiredToService() {
    Profile profile =
        new Profile(
            "ops",
            null,
            null,
            new Profile.ProviderRef("deepseek", "deepseek-chat", null),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            new Profile.Settings(null, null));

    // 20/22 节：注册表已接通，内置工具（含长期记忆工具）查得到；空 tools 声明的 Profile 过滤后仍为空
    assertThat(toolCatalog.find("http_get")).isNotNull();
    assertThat(toolCatalog.find("save_memory")).isNotNull();
    assertThat(toolCatalog.find("recall_memory")).isNotNull();
    assertThat(toolCatalog.find("multi_edit")).isNotNull();
    assertThat(toolCatalog.find("multi_edit").getDescription()).contains("多处精确替换").contains("一次提交");
    assertThat(toolCatalog.find("todo_write")).isNotNull();
    assertThat(toolCatalog.find("todo_write").getDescription())
        .isEqualTo("创建或更新当前会话的任务清单（每次传全量列表）");
    assertThat(toolCatalog.find("web_fetch")).isNotNull();
    assertThat(toolCatalog.find("web_fetch").getDescription())
        .isEqualTo("抓取网页并返回正文（HTML 转 Markdown），用于阅读搜索结果");
    assertThat(toolCatalog.toolsFor(profile)).isEmpty();
    // 22 节：PromptBuilder 的 MemoryProvider 必须是 MemoryServiceImpl（16 节的 null 占位已删）
    assertThat(memoryProvider).isInstanceOf(MemoryServiceImpl.class);
    assertThat(memoryProvider.memorySection(profile)).isBlank();
  }

  @Test
  @DisplayName("装配_长期记忆经PromptBuilder进入本轮上下文")
  void memoryReachesPromptBuilder() {
    Profile profile =
        new Profile(
            "ops-memory",
            null,
            null,
            new Profile.ProviderRef("deepseek", "deepseek-chat", null),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            new Profile.Settings(5, 20));
    memoryService.remember("用户偏好 Java（装配断言）", MemoryScope.CORE, profile);
    Session session = new Session("s-mem", "ops-memory", "cli", "u-1");

    ProviderRequest request = promptBuilder.build(session, profile);

    assertThat(request.content()).contains("用户偏好 Java（装配断言）");
  }

  @Test
  @DisplayName("装配_零key驱动一轮并落一条失败工具审计")
  void process_oneRound_landsFailedToolAudit() {
    Profile profile =
        new Profile(
            "ops",
            null,
            null,
            new Profile.ProviderRef("deepseek", "deepseek-chat", null),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            new Profile.Settings(5, 20));
    profileRegistry.register(profile);
    when(providerService.chatStream(
            anyString(), any(), any(), any(), nullable(CancellationToken.class)))
        .thenReturn(
            new ProviderResponse(
                "", List.of(new ToolCallRequest("c1", "weather_query", "{}")), null))
        .thenReturn(new ProviderResponse("完成", List.of(), null));

    Session session = new Session("s-1", "ops", "cli", "u-1");
    String reply = agentService.process(session, "看看今天天气");

    assertThat(reply).isEqualTo("完成");
    List<ToolInvocation> rows = invocationsOfSession("s-1");
    assertThat(rows).hasSize(1);
    ToolInvocation row = rows.get(0);
    assertThat(row.getSessionId()).isEqualTo("s-1");
    assertThat(row.getToolName()).isEqualTo("weather_query");
    assertThat(row.isSuccess()).isFalse();
    assertThat(row.getErrorMessage()).contains("未注册的工具：weather_query");
    assertThat(row.getTraceId()).isNotBlank();
  }

  @Test
  @DisplayName("装配_零key驱动注册工具成功调用并落成功审计")
  void process_registeredToolSuccess_landsSuccessAudit() throws IOException {
    Path tempFile = Files.createTempFile(Path.of(WORKSPACE_DIR), "qualityos-tool-ok-", ".txt");
    tempFile.toFile().deleteOnExit();
    Files.writeString(tempFile, "hello-tool");
    // Windows 反斜杠会破坏 JSON，统一转正斜杠（JDK 在 Windows 也接受）
    String path = tempFile.toAbsolutePath().toString().replace('\\', '/');

    Profile profile =
        new Profile(
            "ops-reader",
            null,
            null,
            new Profile.ProviderRef("deepseek", "deepseek-chat", null),
            List.of("read_file"),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            new Profile.Settings(5, 20));
    profileRegistry.register(profile);
    when(providerService.chatStream(
            anyString(), any(), any(), any(), nullable(CancellationToken.class)))
        .thenReturn(
            new ProviderResponse(
                "",
                List.of(new ToolCallRequest("c1", "read_file", "{\"path\":\"" + path + "\"}")),
                null))
        .thenReturn(new ProviderResponse("读到了", List.of(), null));

    Session session = new Session("s-2", "ops-reader", "cli", "u-1");
    String reply = agentService.process(session, "读这个文件");

    assertThat(reply).isEqualTo("读到了");
    List<ToolInvocation> rows = invocationsOfSession("s-2");
    assertThat(rows).hasSize(1);
    ToolInvocation row = rows.get(0);
    assertThat(row.getToolName()).isEqualTo("read_file");
    assertThat(row.isSuccess()).isTrue();
    assertThat(row.getTraceId()).isNotBlank();
  }

  private List<ToolInvocation> invocationsOfSession(String sessionId) {
    return toolInvocationRepository.findAll().stream()
        .filter(row -> sessionId.equals(row.getSessionId()))
        .toList();
  }
}
