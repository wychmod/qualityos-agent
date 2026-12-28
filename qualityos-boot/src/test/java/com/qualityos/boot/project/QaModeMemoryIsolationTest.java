package com.qualityos.boot.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.qualityos.core.agent.AgentLoader;
import com.qualityos.core.agent.AgentService;
import com.qualityos.core.context.ContextLoader;
import com.qualityos.core.memory.MemoryCandidateStore;
import com.qualityos.core.memory.MemoryExtractionConfig;
import com.qualityos.core.memory.MemoryExtractor;
import com.qualityos.core.memory.MemoryProvider;
import com.qualityos.core.memory.PostRunMemoryExtractionListener;
import com.qualityos.core.memory.SensitiveExtractionPolicy;
import com.qualityos.core.profile.AgentMode;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.profile.ProfileContext;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.prompt.PromptBuilder;
import com.qualityos.core.provider.ChatMessage;
import com.qualityos.core.provider.ProviderRequest;
import com.qualityos.core.provider.ProviderResponse;
import com.qualityos.core.provider.ProviderService;
import com.qualityos.core.provider.ToolCallRequest;
import com.qualityos.core.provider.Usage;
import com.qualityos.core.react.ReActLoop;
import com.qualityos.core.run.RunMode;
import com.qualityos.core.run.RunStatus;
import com.qualityos.core.session.Session;
import com.qualityos.core.session.SessionMessage;
import com.qualityos.core.session.SessionStore;
import com.qualityos.core.tool.QualityTool;
import com.qualityos.core.tool.ToolAuthorizationService;
import com.qualityos.core.tool.ToolExecutor;
import com.qualityos.core.tool.ToolResult;
import com.qualityos.memory.MemoryService;
import com.qualityos.memory.extraction.LlmMemoryExtractor;
import com.qualityos.memory.extraction.MemoryExtractionExecutor;
import com.qualityos.memory.extraction.MemoryExtractionProperties;
import com.qualityos.memory.tool.MemoryTools;
import com.qualityos.tool.ToolRegistry;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

/**
 * TC-Q02-01：QA 模式零长期记忆召回、全部 3 个记忆工具（save/recall/search）不可见且强行调用 DENIED、终态候选提取增量 = 0；
 * allow_memory_in_qa=true 显式放开；GENERAL 模式保持正常召回、工具可见与异步提取。
 */
class QaModeMemoryIsolationTest {

  @AfterEach
  void clearContext() {
    ProfileContext.restore(null);
  }

  @Test
  @DisplayName("TC-Q02-01：AgentLoader 解析 mode 与 allow_memory_in_qa，并对非法枚举与非布尔值 fail-fast")
  void agentLoaderParsesModeAndAllowMemoryAndRejectsInvalid(@TempDir Path tempDir) {
    AgentLoader loader = new AgentLoader(tempDir, Set.of("mock"));

    String qaMarkdown =
        """
        ---
        name: qa-bot
        mode: qa
        provider:
          name: mock
          model: mock-model
        tools: [save_memory, recall_memory, search_memory, read_file]
        ---
        You are a QA Agent.
        """;
    Profile qaProfile = loader.parse(qaMarkdown, "qa-bot");
    assertThat(qaProfile.mode()).isEqualTo(AgentMode.QA);
    assertThat(qaProfile.allowMemoryInQa()).isFalse();
    assertThat(qaProfile.isQaMemoryRestricted()).isTrue();

    String qaOptInMarkdown =
        """
        ---
        name: qa-opt-in
        mode: qa
        allow_memory_in_qa: true
        provider:
          name: mock
          model: mock-model
        tools: [save_memory, read_file]
        ---
        Opt-in QA Agent.
        """;
    Profile optInProfile = loader.parse(qaOptInMarkdown, "qa-opt-in");
    assertThat(optInProfile.mode()).isEqualTo(AgentMode.QA);
    assertThat(optInProfile.allowMemoryInQa()).isTrue();
    assertThat(optInProfile.isQaMemoryRestricted()).isFalse();

    String defaultMarkdown =
        """
        ---
        name: chat-bot
        provider:
          name: mock
          model: mock-model
        tools: [save_memory]
        ---
        You are a general assistant.
        """;
    Profile generalProfile = loader.parse(defaultMarkdown, "chat-bot");
    assertThat(generalProfile.mode()).isEqualTo(AgentMode.GENERAL);
    assertThat(generalProfile.isQaMemoryRestricted()).isFalse();

    String invalidMode =
        """
        ---
        name: bad-bot
        mode: staging
        provider:
          name: mock
          model: mock-model
        ---
        Bad mode.
        """;
    assertThatThrownBy(() -> loader.parse(invalidMode, "bad-bot"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("staging");

    String invalidBool =
        """
        ---
        name: bad-bool
        mode: qa
        allow_memory_in_qa: "yes"
        provider:
          name: mock
          model: mock-model
        ---
        Bad bool.
        """;
    assertThatThrownBy(() -> loader.parse(invalidBool, "bad-bool"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("allow_memory_in_qa");
  }

  @Test
  @DisplayName(
      "TC-Q02-01：QA 默认隔离全部记忆路径；allow_memory_in_qa=true 放开；GENERAL 正常召回并提交提取；AgentService 端到端零提取")
  void qaModeBlocksAllMemoryPathsWhileOptInAndGeneralWork(@TempDir Path tempDir) {
    ToolRegistry registry = new ToolRegistry();
    AtomicInteger saveCalls = new AtomicInteger();
    AtomicInteger recallCalls = new AtomicInteger();
    AtomicInteger searchCalls = new AtomicInteger();
    registry.register(stubTool("save_memory", saveCalls));
    registry.register(stubTool("recall_memory", recallCalls));
    registry.register(stubTool("search_memory", searchCalls));
    registry.register(stubTool("read_file", new AtomicInteger()));

    MemoryProvider memoryProvider = profile -> "## 历史长期记忆\nSECRET_PAST_MEMORY_TOKEN";
    ToolAuthorizationService authz =
        new ToolAuthorizationService.ToolAuthorizationServiceImpl(registry);
    ContextLoader contextLoader = new ContextLoader(tempDir, tempDir, tempDir);
    PromptBuilder promptBuilder = new PromptBuilder(contextLoader, registry, memoryProvider);

    Profile qaProfile = profileOf("qa-bot", AgentMode.QA, false);
    Profile qaOptInProfile = profileOf("qa-opt-in", AgentMode.QA, true);
    Profile generalProfile = profileOf("chat-bot", AgentMode.GENERAL, false);

    Session session =
        Session.rehydrate(
            "cli:u1:bot",
            "qa-bot",
            "cli",
            "u1",
            "active",
            Instant.now(),
            Instant.now(),
            List.of(SessionMessage.user("run regression")));

    // 1. PromptBuilder：QA 零记忆且 3 个记忆工具全部剔除；allow_memory_in_qa=true 与 GENERAL 均包含
    ProviderRequest qaRequest = promptBuilder.build(session, qaProfile);
    assertThat(promptText(qaRequest)).doesNotContain("SECRET_PAST_MEMORY_TOKEN");
    assertThat(qaRequest.availableTools())
        .extracting(QualityTool::getName)
        .containsExactly("read_file");

    ProviderRequest qaOptInRequest = promptBuilder.build(session, qaOptInProfile);
    assertThat(promptText(qaOptInRequest)).contains("SECRET_PAST_MEMORY_TOKEN");
    assertThat(qaOptInRequest.availableTools())
        .extracting(QualityTool::getName)
        .containsExactly("save_memory", "recall_memory", "search_memory", "read_file");

    ProviderRequest generalRequest = promptBuilder.build(session, generalProfile);
    assertThat(promptText(generalRequest)).contains("SECRET_PAST_MEMORY_TOKEN");
    assertThat(generalRequest.availableTools())
        .extracting(QualityTool::getName)
        .containsExactly("save_memory", "recall_memory", "search_memory", "read_file");

    // 2. ToolExecutor：QA 模式强行调用 3 个记忆工具全部返回 [DENIED:QA_MODE_MEMORY_DENIED]，0 次执行
    ToolExecutor executor =
        new ToolExecutor(registry, (s, t, in, out, ok, err, d) -> {}, null, authz);
    ProfileContext.replace(qaProfile);
    for (String toolName : List.of("save_memory", "recall_memory", "search_memory")) {
      ToolResult denied = executor.execute("cli:u1:bot", new ToolCallRequest("tc", toolName, "{}"));
      assertThat(denied.success()).isFalse();
      assertThat(denied.errorMessage()).contains("[DENIED:QA_MODE_MEMORY_DENIED]");
    }
    assertThat(saveCalls.get() + recallCalls.get() + searchCalls.get()).isZero();

    // 2b. MemoryTools 纵深防御：即使绕过 ToolExecutor 直接调用也会被拒
    MemoryTools memoryTools = new MemoryTools(Mockito.mock(MemoryService.class));
    assertThatThrownBy(() -> memoryTools.saveMemory("secret", "core"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("QA");

    // 3. LlmMemoryExtractor：QA 阻断；GENERAL 与 allow_memory_in_qa=true 正常提交
    MemoryCandidateStore candidateStore = Mockito.mock(MemoryCandidateStore.class);
    ProviderService mockProvider = Mockito.mock(ProviderService.class);
    Mockito.when(mockProvider.chat(Mockito.anyString(), Mockito.any(), Mockito.any()))
        .thenReturn(new ProviderResponse("[]", List.of(), new Usage(5, 5, 10)));
    MemoryExtractionProperties props =
        new MemoryExtractionProperties(true, 1, 8, Duration.ofSeconds(5), "", "");
    MemoryExtractionExecutor extractionExecutor = new MemoryExtractionExecutor(1, 8);
    try {
      LlmMemoryExtractor extractor =
          new LlmMemoryExtractor(
              candidateStore,
              mockProvider,
              extractionExecutor,
              props,
              null,
              null,
              Clock.systemUTC());
      assertThat(
              extractor.submitAsync(
                  new MemoryExtractor.ExtractionRequest(
                      "run-qa-1", RunMode.NORMAL, RunStatus.COMPLETED, session, qaProfile)))
          .isEqualTo(MemoryExtractor.SubmitOutcome.SKIPPED_SCOPE_EXCLUDED);
      assertThat(
              extractor.submitAsync(
                  new MemoryExtractor.ExtractionRequest(
                      "run-gen-1", RunMode.NORMAL, RunStatus.COMPLETED, session, generalProfile)))
          .isEqualTo(MemoryExtractor.SubmitOutcome.SUBMITTED);
      assertThat(
              extractor.submitAsync(
                  new MemoryExtractor.ExtractionRequest(
                      "run-opt-1", RunMode.NORMAL, RunStatus.COMPLETED, session, qaOptInProfile)))
          .isEqualTo(MemoryExtractor.SubmitOutcome.SUBMITTED);
    } finally {
      extractionExecutor.close();
    }

    // 4. AgentService 端到端：QA 运行结束短路，PostRunMemoryExtractionListener 收到 0 次调用
    ProfileRegistry profileRegistry = new ProfileRegistry();
    profileRegistry.register(qaProfile);
    profileRegistry.register(generalProfile);
    ProviderService agentProvider =
        (sid, prof, req) -> new ProviderResponse("qa-done", List.of(), new Usage(8, 4, 12));
    SessionStore inMemoryStore = s -> {};
    PostRunMemoryExtractionListener spyListener =
        Mockito.mock(PostRunMemoryExtractionListener.class);
    ReActLoop loop = new ReActLoop(agentProvider, promptBuilder, executor);
    AgentService agentService =
        new AgentService(profileRegistry, loop, inMemoryStore, null, null, null, spyListener);
    Session qaSession = new Session("cli:u1:qa-e2e", "qa-bot", "cli", "u1");
    String reply = agentService.process(qaSession, "run regression");
    assertThat(reply).isEqualTo("qa-done");
    Mockito.verifyNoInteractions(spyListener);
  }

  private static Profile profileOf(String name, AgentMode mode, boolean allowMemoryInQa) {
    MemoryExtractionConfig enabledExtraction =
        new MemoryExtractionConfig(
            true,
            null,
            null,
            Set.of(),
            Set.of(),
            null,
            5,
            SensitiveExtractionPolicy.FLAG_FOR_REVIEW);
    return new Profile(
        name,
        mode.name(),
        new Profile.Identity(name, "Agent"),
        new Profile.ProviderRef("mock", "mock-model", 0.0),
        List.of("save_memory", "recall_memory", "search_memory", "read_file"),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(10, 20),
        Profile.ToolDiscoveryConfig.DISABLED,
        Profile.DelegationConfig.DISABLED,
        enabledExtraction,
        Profile.RepeatedFailureConfig.DISABLED,
        List.of(),
        mode,
        allowMemoryInQa);
  }

  private static String promptText(ProviderRequest request) {
    if (request.hasStructuredMessages()) {
      return request.messages().stream()
          .map(ChatMessage::content)
          .filter(c -> c != null)
          .reduce("", (a, b) -> a + "\n" + b);
    }
    return request.content() == null ? "" : request.content();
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
        return ToolResult.success("ok");
      }
    };
  }
}
