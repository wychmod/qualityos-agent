package com.qualityos.boot.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.when;

import com.qualityos.cli.QualityOsRuntime;
import com.qualityos.core.agent.AgentService;
import com.qualityos.core.knowledge.QaDocType;
import com.qualityos.core.knowledge.QaDocumentIngestRequest;
import com.qualityos.core.knowledge.QaKnowledgeSearchRequest;
import com.qualityos.core.knowledge.QaKnowledgeService;
import com.qualityos.core.profile.AgentMode;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.provider.ProviderResponse;
import com.qualityos.core.provider.ProviderService;
import com.qualityos.core.provider.ToolCallRequest;
import com.qualityos.core.run.CancellationToken;
import com.qualityos.core.schema.QaSchemaCatalog;
import com.qualityos.core.security.ForbiddenException;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.security.PrincipalType;
import com.qualityos.core.security.UnauthenticatedException;
import com.qualityos.core.session.Session;
import com.qualityos.storage.ToolInvocation;
import com.qualityos.storage.ToolInvocationRepository;
import com.qualityos.web.api.QaKnowledgeApiController;
import com.qualityos.web.api.dto.QaKnowledgeSearchBody;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** TC-Q08-04 / 05：跨项目隔离、越权 403，以及 QA 模式引用 sourceKey 且不写记忆。 */
@SpringBootTest(classes = QualityOsRuntime.class)
class QaKnowledgeIsolationAndReactTest {

  private static final String SOURCE_KEY = "defect/pay.yaml";
  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath();
  private static final String WORKSPACE_DIR = tempWorkspacePath();

  @DynamicPropertySource
  static void overrideDatasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add("workspace.root", () -> WORKSPACE_DIR);
    registry.add("file.allowed_paths[0]", () -> WORKSPACE_DIR);
  }

  @Autowired private QaKnowledgeService qaKnowledgeService;
  @Autowired private QaKnowledgeApiController controller;
  @Autowired private AgentService agentService;
  @Autowired private ProfileRegistry profileRegistry;
  @Autowired private ToolInvocationRepository toolInvocationRepository;
  @Autowired private JdbcTemplate jdbc;

  @MockitoBean private ProviderService providerService;

  @Test
  @DisplayName("TC-Q08-04 其它项目检索不到文档，未授权主体得到 403")
  void crossProjectSearchLeaksNothingAndUnauthorizedIsForbidden() {
    try (ProjectContextHolder.Scope ignored =
        ProjectContextHolder.open(new ProjectContext("order", "local"))) {
      qaKnowledgeService.ingest(defect("order isolation"));
    }

    try (ProjectContextHolder.Scope ignored =
        ProjectContextHolder.open(new ProjectContext("payment", "local"))) {
      assertThat(
              qaKnowledgeService
                  .search(new QaKnowledgeSearchRequest("ERR_PAY_9001", null, null, null, 5))
                  .hits())
          .isEmpty();
    }

    Principal paymentOnly =
        new Principal(
            "pay-user", PrincipalType.USER, Set.of(), Set.of(), Set.of("payment"), Set.of("local"));
    try (ProjectContextHolder.Scope ignored =
            ProjectContextHolder.open(new ProjectContext("order", "local"));
        PrincipalContext.Scope principal = PrincipalContext.open(paymentOnly)) {
      assertThatThrownBy(
              () ->
                  controller.search(
                      null, new QaKnowledgeSearchBody("ERR_PAY_9001", null, null, null, 5)))
          .isInstanceOf(ForbiddenException.class);
    }

    try (ProjectContextHolder.Scope ignored =
            ProjectContextHolder.open(new ProjectContext("order", "local"));
        PrincipalContext.Scope principal = PrincipalContext.open(Principal.ANONYMOUS)) {
      assertThatThrownBy(
              () ->
                  controller.search(
                      null, new QaKnowledgeSearchBody("ERR_PAY_9001", null, null, null, 5)))
          .isInstanceOf(UnauthenticatedException.class);
    }
  }

  @Test
  @DisplayName("TC-Q08-05 QA 模式调用 search_qa_knowledge 并在结构化输出中引用 sourceKey")
  void qaAgentCitesSourceKeyWithoutMemory() {
    Profile profile =
        new Profile(
                "qa-rag",
                null,
                null,
                new Profile.ProviderRef("deepseek", "deepseek-chat", null),
                List.of("search_qa_knowledge"),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                new Profile.Settings(5, 20),
                null,
                null,
                null,
                null,
                List.of(),
                AgentMode.QA,
                false)
            .withDefaultOutputSchema(QaSchemaCatalog.shared().resolve("qa.test_cases.v1"));
    profileRegistry.register(profile);
    String answer =
        """
        {"suiteName":"支付缺陷","cases":[{"id":"C1","title":"引用 defect/pay.yaml","priority":"P0","preconditions":["已索引"],"steps":[{"stepNo":1,"action":"检索","expectedAssertion":"命中 defect/pay.yaml"}],"tags":["pay"]}]}
        """;
    when(providerService.chatStream(
            anyString(), any(), any(), any(), nullable(CancellationToken.class)))
        .thenReturn(
            new ProviderResponse(
                "",
                List.of(
                    new ToolCallRequest(
                        "c-qa", "search_qa_knowledge", "{\"query\":\"ERR_PAY_9001\"}")),
                null))
        .thenReturn(new ProviderResponse(answer, List.of(), null));

    int memories = memoryRows();
    String reply;
    try (ProjectContextHolder.Scope ignored =
        ProjectContextHolder.open(new ProjectContext("qaorder", "local"))) {
      qaKnowledgeService.ingest(defect("qa react"));
      Session session = new Session("s-qa-08", "qa-rag", "cli", "u-qa");
      reply = agentService.process(session, "查找支付错误码");
    }

    assertThat(reply).contains(SOURCE_KEY);
    List<ToolInvocation> rows =
        toolInvocationRepository.findAll().stream()
            .filter(row -> "s-qa-08".equals(row.getSessionId()))
            .toList();
    assertThat(rows).extracting(ToolInvocation::getToolName).contains("search_qa_knowledge");
    assertThat(rows).allMatch(ToolInvocation::isSuccess);
    assertThat(rows)
        .filteredOn(row -> "search_qa_knowledge".equals(row.getToolName()))
        .extracting(ToolInvocation::getResultJson)
        .anyMatch(json -> json != null && json.contains(SOURCE_KEY));
    assertThat(rows)
        .extracting(ToolInvocation::getToolName)
        .doesNotContain("save_memory", "recall_memory", "search_memory");
    assertThat(memoryRows()).isEqualTo(memories);
  }

  private static QaDocumentIngestRequest defect(String detail) {
    return new QaDocumentIngestRequest(
        SOURCE_KEY,
        QaDocType.DEFECT_HISTORY,
        "1",
        List.of("pay"),
        """
        - defectId: D-9001
          severity: HIGH
          module: pay
          fixCommit: abc
          detail: %s ERR_PAY_9001
        """
            .formatted(detail));
  }

  private int memoryRows() {
    Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM memory_entries", Integer.class);
    return count == null ? 0 : count;
  }

  private static String tempDbPath() {
    try {
      Path path = Files.createTempFile("qualityos-qa-react-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private static String tempWorkspacePath() {
    try {
      Path path = Files.createTempDirectory("qualityos-qa-workspace-");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }
}
