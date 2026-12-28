package com.qualityos.boot;

import com.qualityos.core.memory.MemoryCandidateStore;
import com.qualityos.core.memory.MemoryConfirmationService;
import com.qualityos.core.memory.MemoryExtractor;
import com.qualityos.core.memory.MemoryProvider;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.provider.ProviderService;
import com.qualityos.core.security.AccessAuthorizer;
import com.qualityos.core.security.SensitiveDataSanitizer;
import com.qualityos.core.session.SessionManager;
import com.qualityos.memory.LongTermMemoryStore;
import com.qualityos.memory.MemoryService;
import com.qualityos.memory.MemoryServiceImpl;
import com.qualityos.memory.confirmation.MemoryConfirmationServiceImpl;
import com.qualityos.memory.confirmation.StartupMemoryReconciler;
import com.qualityos.memory.extraction.LlmMemoryExtractor;
import com.qualityos.memory.extraction.MemoryExtractionExecutor;
import com.qualityos.memory.extraction.MemoryExtractionProperties;
import com.qualityos.memory.extraction.MemoryRecallProperties;
import com.qualityos.memory.extraction.MemoryReconciliationProperties;
import com.qualityos.memory.store.MarkdownMemoryStore;
import com.qualityos.memory.store.SqliteMemoryStore;
import com.qualityos.memory.tool.MemoryTools;
import com.qualityos.storage.LlmCallRepository;
import com.qualityos.storage.memory.JpaMemoryCandidateStore;
import com.qualityos.storage.memory.MemoryCandidateRepository;
import com.qualityos.storage.memory.MemoryEntryRepository;
import java.nio.file.Path;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 长期记忆的装配配置：按 {@code memory.backend} 选择后端，把 {@link MemoryService} 注册为 {@link MemoryProvider}，并提供
 * {@link MemoryTools} bean 供 {@code ToolConfiguration} 注册。
 *
 * <p>{@code MemoryService} 是容器内唯一的 {@link MemoryProvider}——装配确定性靠「无第二处定义」，刻意不用
 * {@code @ConditionalOnMissingBean}（在常规 {@code @Configuration} 上条件求值依赖解析顺序，不可靠）。
 *
 * <p>027 起追加：候选存储、后台提取执行器与提取器、两阶段确认服务、启动对账。后台提取执行器<b>不注册第二个 {@code TaskDecorator}</b>，改用 018 {@code
 * RuntimeContextSnapshot} 显式传播上下文。
 */
@Configuration
@EnableConfigurationProperties({
  MemoryExtractionProperties.class,
  MemoryReconciliationProperties.class,
  MemoryRecallProperties.class
})
public class MemoryConfiguration {

  @Bean
  public MemoryService memoryService(
      LongTermMemoryStore store, Clock clock, MemoryRecallProperties recallProperties) {
    return new MemoryServiceImpl(
        store,
        clock,
        recallProperties.minScore(),
        recallProperties.maxArchivalEntries(),
        recallProperties.maxArchivalChars());
  }

  @Bean
  public MemoryTools memoryTools(MemoryService memoryService) {
    return new MemoryTools(memoryService);
  }

  @Bean
  public LongTermMemoryStore longTermMemoryStore(
      @Value("${memory.backend:markdown}") String backend,
      @Value("${workspace.root:.qualityos}") String workspaceRoot,
      ObjectProvider<MemoryEntryRepository> repositoryProvider,
      Clock clock) {
    return resolveMemoryStore(backend, Path.of(workspaceRoot), repositoryProvider, clock);
  }

  /** 按 {@code memory.backend} 解析受支持的长期记忆后端；仅支持 {@code markdown} 与 {@code sqlite}，其余一律 fail-fast。 */
  static LongTermMemoryStore resolveMemoryStore(
      String backend,
      Path workspaceRoot,
      ObjectProvider<MemoryEntryRepository> repositoryProvider,
      Clock clock) {
    String normalized = asciiLower(backend);
    switch (normalized) {
      case "markdown":
        return new MarkdownMemoryStore(workspaceRoot, clock);
      case "sqlite":
        return new SqliteMemoryStore(repositoryProvider.getObject(), clock);
      default:
        throw new IllegalArgumentException(
            "Unsupported memory.backend: '" + backend + "' (supported: markdown, sqlite)");
    }
  }

  /** 逐字符 ASCII 小写归一，避免触发 FindSecBugs {@code IMPROPER_UNICODE}。 */
  private static String asciiLower(String value) {
    if (value == null) {
      return "";
    }
    String trimmed = value.trim();
    StringBuilder out = new StringBuilder(trimmed.length());
    for (int i = 0; i < trimmed.length(); i++) {
      char c = trimmed.charAt(i);
      if (c >= 'A' && c <= 'Z') {
        out.append((char) (c + ('a' - 'A')));
      } else {
        out.append(c);
      }
    }
    return out.toString();
  }

  /** 027：候选存储（JPA 实现），跨后端统一落在 SQLite / PostgreSQL。 */
  @Bean
  public MemoryCandidateStore memoryCandidateStore(MemoryCandidateRepository repository) {
    return new JpaMemoryCandidateStore(repository);
  }

  /** 027：有界后台提取执行器（虚拟线程 + 有界队列，不注册第二个 TaskDecorator）。 */
  @Bean(destroyMethod = "close")
  public MemoryExtractionExecutor memoryExtractionExecutor(MemoryExtractionProperties properties) {
    return new MemoryExtractionExecutor(properties.maxConcurrency(), properties.queueCapacity());
  }

  /** 027：终态后异步候选提取器。 */
  @Bean
  public MemoryExtractor memoryExtractor(
      MemoryCandidateStore candidateStore,
      ProviderService providerService,
      MemoryExtractionExecutor memoryExtractionExecutor,
      MemoryExtractionProperties properties,
      SensitiveDataSanitizer sanitizer,
      LlmCallRepository llmCallRepository,
      Clock clock) {
    return new LlmMemoryExtractor(
        candidateStore,
        providerService,
        memoryExtractionExecutor,
        properties,
        sanitizer,
        llmCallRepository,
        clock);
  }

  /** 027：候选审核 / 两阶段确认 / 对账 / 授权事实管理门面。 */
  @Bean
  public MemoryConfirmationService memoryConfirmationService(
      MemoryCandidateStore candidateStore,
      MemoryService memoryService,
      LongTermMemoryStore store,
      AccessAuthorizer authorizer,
      SessionManager sessionManager,
      ProfileRegistry profileRegistry,
      SensitiveDataSanitizer sanitizer,
      Clock clock) {
    return new MemoryConfirmationServiceImpl(
        candidateStore,
        memoryService,
        store,
        authorizer,
        sessionManager,
        profileRegistry,
        sanitizer,
        clock);
  }

  /** 027：启动期候选对账（受 {@code qualityos.memory.reconciliation.on-startup} 控制）。 */
  @Bean
  public StartupMemoryReconciler startupMemoryReconciler(
      MemoryConfirmationService confirmationService, MemoryReconciliationProperties properties) {
    return new StartupMemoryReconciler(confirmationService, properties);
  }
}
