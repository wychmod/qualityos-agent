package com.qualityos.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.provider.LlmCallAuditEntry;
import com.qualityos.core.provider.ToolCallRequest;
import com.qualityos.core.provider.Usage;
import com.qualityos.core.run.RunMode;
import com.qualityos.core.run.RunRecord;
import com.qualityos.core.run.RunStatus;
import com.qualityos.core.run.RuntimeContextSnapshot;
import com.qualityos.core.security.DefaultAccessAuthorizer;
import com.qualityos.core.security.ForbiddenException;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalType;
import com.qualityos.core.security.RunAction;
import com.qualityos.core.security.SessionAction;
import com.qualityos.core.security.SessionVisibility;
import com.qualityos.core.session.Session;
import com.qualityos.core.session.SessionCursorCodec;
import com.qualityos.core.session.SessionManager;
import com.qualityos.core.session.SessionPage;
import com.qualityos.core.session.SessionQuery;
import com.qualityos.core.tool.ParallelToolDispatcher;
import com.qualityos.core.tool.QualityTool;
import com.qualityos.core.tool.SideEffectClass;
import com.qualityos.core.tool.ToolCatalog;
import com.qualityos.core.tool.ToolExecutionAttributes;
import com.qualityos.core.tool.ToolExecutor;
import com.qualityos.core.tool.ToolGrant;
import com.qualityos.core.tool.ToolResult;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * TC-Q02-02：20 路并发虚拟线程交替 (proj-a, fat) 与 (proj-b, uat)，走真实 ParallelToolDispatcher、
 * JpaSessionManager、JpaRunStore、JpaLlmCallAuditor 与 JpaToolInvocationAuditor， 验证四张核心表 100%
 * 零串味、跨项目查询/对象鉴权隔离与粘性会话按项目分片。
 */
@SpringBootTest(classes = StorageTestApplication.class)
class ProjectContextPropagationTest {

  private static final String DB_URL = "jdbc:sqlite:" + tempDb();

  @DynamicPropertySource
  static void overrideDatasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add("spring.flyway.locations", () -> "classpath:db/migration/{vendor}");
    registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
    registry.add(
        "spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
  }

  @Autowired private SessionRepository sessionRepository;
  @Autowired private RunRepository runRepository;
  @Autowired private LlmCallRepository llmCallRepository;
  @Autowired private ToolInvocationRepository toolInvocationRepository;

  @AfterEach
  void clearContext() {
    ProjectContextHolder.clear();
  }

  @Test
  @DisplayName("TC-Q02-02：20 并发虚拟线程经真实 ParallelToolDispatcher + JPA 落库，四表 100% 零串味且跨项目查/读均隔离")
  void twentyConcurrentVirtualThreadsPreserveProjectAcrossAllFourTablesAndQueries()
      throws Exception {
    JpaSessionManager sessionManager =
        new JpaSessionManager(
            sessionRepository, new SessionCursorCodec(Clock.systemUTC(), Duration.ofHours(1)));
    JpaRunStore runStore = new JpaRunStore(runRepository);
    JpaLlmCallAuditor llmAuditor = new JpaLlmCallAuditor(llmCallRepository);
    JpaToolInvocationAuditor toolAuditor = new JpaToolInvocationAuditor(toolInvocationRepository);

    QualityTool readTool = readOnlyTool("read_probe");
    QualityTool httpTool = readOnlyTool("http_probe");
    ToolCatalog catalog =
        new ToolCatalog() {
          @Override
          public List<QualityTool> toolsFor(Profile p) {
            return List.of(readTool, httpTool);
          }

          @Override
          public QualityTool find(String name) {
            if ("read_probe".equals(name)) {
              return readTool;
            }
            if ("http_probe".equals(name)) {
              return httpTool;
            }
            return null;
          }
        };

    ToolExecutor toolExecutor = new ToolExecutor(catalog, toolAuditor);
    ParallelToolDispatcher dispatcher =
        new ParallelToolDispatcher(toolExecutor, catalog, 4, Clock.systemUTC());
    Profile profile =
        new Profile(
            "qa-bot",
            "qa",
            new Profile.Identity("QA", "test"),
            new Profile.ProviderRef("mock", "mock-m", 0.0),
            List.of("read_probe", "http_probe"),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            new Profile.Settings(10, 20));
    ToolGrant grant = ToolGrant.fromProfile(profile);

    int concurrency = 20;
    List<String> sessionIds = new ArrayList<>();
    try (ExecutorService outerPool = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<String>> futures = new ArrayList<>();
      for (int i = 0; i < concurrency; i++) {
        int index = i;
        boolean groupA = (index % 2 == 0);
        ProjectContext expected =
            groupA ? new ProjectContext("proj-a", "fat") : new ProjectContext("proj-b", "uat");
        String runId = "run-tc02-" + index;

        futures.add(
            outerPool.submit(
                () -> {
                  try (ProjectContextHolder.Scope ignored = ProjectContextHolder.open(expected)) {
                    Session created =
                        sessionManager.openOwned(
                            "web",
                            "user-" + index,
                            "qa-bot",
                            SessionManager.OpenIntent.NEW,
                            "owner-" + index,
                            SessionVisibility.PROTECTED);
                    Instant now = Instant.now();
                    runStore.insert(
                        new RunRecord(
                            runId,
                            created.id(),
                            null,
                            "qa-bot",
                            "web_stream",
                            RunMode.NORMAL,
                            "owner-" + index,
                            "trace-" + index,
                            RunStatus.COMPLETED,
                            "NATURAL",
                            null,
                            false,
                            1L,
                            now,
                            now,
                            now.plusSeconds(60),
                            now,
                            now));
                    RuntimeContextSnapshot snapshot = RuntimeContextSnapshot.capture();
                    snapshot
                        .wrapRunnable(
                            () ->
                                llmAuditor.record(
                                    new LlmCallAuditEntry(
                                        created.id(),
                                        runId,
                                        1,
                                        "mock",
                                        "mock-model",
                                        new Usage(10, 5, 15),
                                        true,
                                        null,
                                        12L)))
                        .run();
                    // 通过真实 ParallelToolDispatcher 在内部虚拟线程上并发执行两个只读工具
                    ParallelToolDispatcher.DispatchOutcome outcome =
                        dispatcher.dispatch(
                            created.id(),
                            profile,
                            grant,
                            List.of(
                                new ToolCallRequest("tc-" + index + "-1", "read_probe", "{}"),
                                new ToolCallRequest("tc-" + index + "-2", "http_probe", "{}")),
                            ParallelToolDispatcher.ExecutionGate.open());
                    assertThat(outcome.results()).hasSize(2);
                    return created.id();
                  }
                }));
      }
      for (Future<String> f : futures) {
        sessionIds.add(f.get());
      }
    }

    assertThat(sessionIds).hasSize(concurrency);
    List<RunEntity> runs = runRepository.findAll();
    List<LlmCall> llmCalls = llmCallRepository.findAll();
    List<ToolInvocation> toolCalls = toolInvocationRepository.findAll();
    assertThat(runs).hasSize(concurrency);
    assertThat(llmCalls).hasSize(concurrency);
    assertThat(toolCalls).hasSize(concurrency * 2);

    for (int i = 0; i < concurrency; i++) {
      boolean groupA = (i % 2 == 0);
      String expectedProject = groupA ? "proj-a" : "proj-b";
      String expectedEnv = groupA ? "fat" : "uat";
      String sid = sessionIds.get(i);
      Session hydrated = sessionManager.get(sid).orElseThrow();
      assertThat(hydrated.projectId()).isEqualTo(expectedProject);
      assertThat(hydrated.env()).isEqualTo(expectedEnv);

      RunRecord hydratedRun = runStore.findById("run-tc02-" + i).orElseThrow();
      assertThat(hydratedRun.projectId()).isEqualTo(expectedProject);
      assertThat(hydratedRun.env()).isEqualTo(expectedEnv);
    }

    for (LlmCall call : llmCalls) {
      int idx = Integer.parseInt(call.getRunId().substring("run-tc02-".length()));
      boolean groupA = (idx % 2 == 0);
      assertThat(call.getProjectId()).isEqualTo(groupA ? "proj-a" : "proj-b");
      assertThat(call.getEnv()).isEqualTo(groupA ? "fat" : "uat");
    }
    for (ToolInvocation inv : toolCalls) {
      int idx = Integer.parseInt(inv.getToolCallId().split("-")[1]);
      boolean groupA = (idx % 2 == 0);
      assertThat(inv.getProjectId()).isEqualTo(groupA ? "proj-a" : "proj-b");
      assertThat(inv.getEnv()).isEqualTo(groupA ? "fat" : "uat");
    }

    // 验证查询隔离与对象级鉴权隔离
    Principal projAAdmin =
        new Principal(
            "admin-a",
            PrincipalType.ADMIN,
            Set.of("ADMIN"),
            Set.of(),
            Set.of("proj-a"),
            Set.of("fat"));
    DefaultAccessAuthorizer authorizer = new DefaultAccessAuthorizer(false);

    try (ProjectContextHolder.Scope ignored =
        ProjectContextHolder.open(new ProjectContext("proj-a", "fat"))) {
      List<Session> visible = sessionManager.listRecentVisible(50, null, projAAdmin);
      assertThat(visible).hasSize(10);
      assertThat(visible).allMatch(s -> "proj-a".equals(s.projectId()) && "fat".equals(s.env()));

      SessionPage page = sessionManager.search(SessionQuery.firstPage(50), projAAdmin);
      assertThat(page.items()).hasSize(10);
      assertThat(page.items())
          .allMatch(item -> "proj-a".equals(item.projectId()) && "fat".equals(item.env()));

      // 越权读取 proj-b/uat 的会话与运行必须被 DefaultAccessAuthorizer 拒绝
      Session projBSession = sessionManager.get(sessionIds.get(1)).orElseThrow();
      RunRecord projBRun = runStore.findById("run-tc02-1").orElseThrow();
      assertThatThrownBy(
              () -> authorizer.requireSessionAccess(projAAdmin, projBSession, SessionAction.READ))
          .isInstanceOf(ForbiddenException.class);
      assertThatThrownBy(() -> authorizer.requireRunAccess(projAAdmin, projBRun, RunAction.READ))
          .isInstanceOf(ForbiddenException.class);
    }

    // 验证粘性会话（如 admin:console:qa-bot）按 (projectId, env) 隔离，不共享同一行
    Session stickyA;
    try (ProjectContextHolder.Scope ignored =
        ProjectContextHolder.open(new ProjectContext("proj-a", "fat"))) {
      stickyA = sessionManager.getOrCreate("admin", "console", "qa-bot");
    }
    Session stickyB;
    try (ProjectContextHolder.Scope ignored =
        ProjectContextHolder.open(new ProjectContext("proj-b", "uat"))) {
      stickyB = sessionManager.getOrCreate("admin", "console", "qa-bot");
    }
    assertThat(stickyA.id()).isNotEqualTo(stickyB.id());
    assertThat(stickyA.projectId()).isEqualTo("proj-a");
    assertThat(stickyB.projectId()).isEqualTo("proj-b");
  }

  private static QualityTool readOnlyTool(String name) {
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
      public ToolExecutionAttributes executionAttributes() {
        return new ToolExecutionAttributes(true, true, SideEffectClass.READ_ONLY);
      }

      @Override
      public ToolResult execute(JsonNode input) {
        ProjectContext ctx = ProjectContextHolder.current();
        return ToolResult.success(ctx.projectId() + "/" + ctx.env());
      }
    };
  }

  private static String tempDb() {
    try {
      Path file = Files.createTempFile("qualityos-project-ctx-test-", ".db");
      file.toFile().deleteOnExit();
      return file.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
