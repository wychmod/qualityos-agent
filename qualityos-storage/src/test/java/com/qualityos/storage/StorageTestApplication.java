package com.qualityos.storage;

import com.qualityos.storage.notify.JpaNotifyChannelStore;
import com.qualityos.storage.notify.NotifyChannelRepository;
import com.qualityos.storage.scheduler.JpaScheduledTaskStore;
import com.qualityos.storage.scheduler.ScheduledTaskRepository;
import com.qualityos.storage.scheduler.TaskExecutionRepository;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/** storage 模块测试引导类：真 JPA + 真 Flyway（本地默认档 SQLite），只为仓库层验收而存在。 */
@SpringBootApplication
public class StorageTestApplication {

  @Bean
  public JpaLlmCallAuditor jpaLlmCallAuditor(LlmCallRepository llmCallRepository) {
    return new JpaLlmCallAuditor(llmCallRepository);
  }

  @Bean
  public JpaToolInvocationAuditor jpaToolInvocationAuditor(
      ToolInvocationRepository toolInvocationRepository) {
    return new JpaToolInvocationAuditor(toolInvocationRepository);
  }

  @Bean
  public JpaSessionManager jpaSessionManager(SessionRepository sessionRepository) {
    return new JpaSessionManager(sessionRepository);
  }

  @Bean
  public com.qualityos.storage.sandbox.JpaSandboxWhitelistStore sandboxWhitelistStore(
      com.qualityos.storage.sandbox.SandboxWhitelistEntryRepository entryRepository,
      com.qualityos.storage.sandbox.SandboxWhitelistSeedRepository seedRepository) {
    return new com.qualityos.storage.sandbox.JpaSandboxWhitelistStore(
        entryRepository, seedRepository);
  }

  @Bean
  public JpaScheduledTaskStore scheduledTaskStore(
      ScheduledTaskRepository taskRepository, TaskExecutionRepository executionRepository) {
    return new JpaScheduledTaskStore(taskRepository, executionRepository);
  }

  @Bean
  public JpaNotifyChannelStore notifyChannelStore(NotifyChannelRepository repository) {
    return new JpaNotifyChannelStore(repository);
  }

  /** 063：知识库双方言 ChunkStore 的 SQLite 契约测试入口。 */
  @Bean
  public com.qualityos.storage.knowledge.JdbcKnowledgeChunkStore knowledgeChunkStore(
      com.qualityos.storage.knowledge.KnowledgeBaseRepository knowledgeBases,
      com.qualityos.storage.knowledge.KnowledgeGenerationRepository generations,
      com.qualityos.storage.knowledge.KnowledgeDocumentRepository documents,
      com.qualityos.storage.knowledge.KnowledgeChunkRepository chunks,
      com.qualityos.storage.knowledge.KnowledgeEmbeddingRepository embeddings,
      org.springframework.jdbc.core.JdbcTemplate jdbcTemplate) {
    return new com.qualityos.storage.knowledge.JdbcKnowledgeChunkStore(
        knowledgeBases, generations, documents, chunks, embeddings, jdbcTemplate);
  }

  /** 019：工具结果引用存储（原文回退读取口复用 {@link JpaSessionManager}）。 */
  @Bean
  public com.qualityos.storage.prompt.JpaToolResultRefStore toolResultRefStore(
      com.qualityos.storage.prompt.ToolResultRefRepository repository,
      JpaSessionManager sessionManager) {
    return new com.qualityos.storage.prompt.JpaToolResultRefStore(repository, sessionManager);
  }

  /** 019：版本化会话摘要存储。 */
  @Bean
  public com.qualityos.storage.prompt.JpaSessionSummaryStore sessionSummaryStore(
      com.qualityos.storage.prompt.SessionSummaryRepository repository) {
    return new com.qualityos.storage.prompt.JpaSessionSummaryStore(repository);
  }

  /** 024：会话清单与共享任务存储共用的时钟。 */
  @Bean
  public java.time.Clock taskClock() {
    return java.time.Clock.systemUTC();
  }

  /** 024：会话任务清单持久化。 */
  @Bean
  public com.qualityos.storage.task.JpaSessionTodoStore sessionTodoStore(
      com.qualityos.storage.task.SessionTodoRepository repository,
      java.time.Clock taskClock,
      org.springframework.transaction.PlatformTransactionManager transactionManager) {
    return new com.qualityos.storage.task.JpaSessionTodoStore(
        repository, taskClock, transactionManager);
  }

  /** 025：受保护文件变更记录持久化。 */
  @Bean
  public com.qualityos.storage.filechange.JpaFileChangeStore fileChangeStore(
      com.qualityos.storage.filechange.FileChangeRecordRepository repository,
      java.time.Clock taskClock,
      org.springframework.transaction.PlatformTransactionManager transactionManager) {
    return new com.qualityos.storage.filechange.JpaFileChangeStore(
        repository, taskClock, transactionManager);
  }

  /** 025：任务隔离工作区持久化。 */
  @Bean
  public com.qualityos.storage.filechange.JpaTaskWorkspaceStore taskWorkspaceStore(
      com.qualityos.storage.filechange.TaskWorkspaceRepository repository,
      java.time.Clock taskClock) {
    return new com.qualityos.storage.filechange.JpaTaskWorkspaceStore(repository, taskClock);
  }

  /** 025：按 tool_invocations 探测未确认归属的改动。 */
  @Bean
  public com.qualityos.storage.filechange.JpaUncoveredChangeDetector uncoveredChangeDetector(
      ToolInvocationRepository toolInvocationRepository) {
    return new com.qualityos.storage.filechange.JpaUncoveredChangeDetector(
        toolInvocationRepository);
  }

  /** 027：记忆候选持久化（与生产一致，由配置类显式装配而非组件扫描）。 */
  @org.springframework.context.annotation.Bean
  public com.qualityos.storage.memory.JpaMemoryCandidateStore memoryCandidateStoreBean(
      com.qualityos.storage.memory.MemoryCandidateRepository repository) {
    return new com.qualityos.storage.memory.JpaMemoryCandidateStore(repository);
  }

  /** 028：Skill 包版本登记持久化（与生产一致，由配置类显式装配而非组件扫描）。 */
  @Bean
  public com.qualityos.storage.skill.JpaSkillPackageStore skillPackageStoreBean(
      com.qualityos.storage.skill.SkillPackageRepository repository) {
    return new com.qualityos.storage.skill.JpaSkillPackageStore(repository);
  }

  /** 028：MCP 服务配置持久化（与生产一致，由配置类显式装配而非组件扫描）。 */
  @Bean
  public com.qualityos.storage.mcp.JpaMcpServerConfigStore mcpServerConfigStoreBean(
      com.qualityos.storage.mcp.McpServerConfigRepository repository) {
    return new com.qualityos.storage.mcp.JpaMcpServerConfigStore(repository);
  }

  /** 029：Hook 规则持久化（与生产一致，由配置类显式装配而非组件扫描）。 */
  @Bean
  public com.qualityos.storage.hook.JpaHookRuleStore hookRuleStoreBean(
      com.qualityos.storage.hook.HookRuleRepository repository) {
    return new com.qualityos.storage.hook.JpaHookRuleStore(repository);
  }

  /** 029：Hook 执行审计与原子去重（短事务 + 库级唯一约束）。 */
  @Bean
  public com.qualityos.storage.hook.JpaHookExecutionAuditor hookExecutionAuditorBean(
      com.qualityos.storage.hook.HookExecutionRepository repository,
      org.springframework.transaction.PlatformTransactionManager transactionManager) {
    return new com.qualityos.storage.hook.JpaHookExecutionAuditor(repository, transactionManager);
  }

  /** 057：运行快照持久化（与生产一致，由配置类显式装配而非组件扫描）。 */
  @Bean
  public com.qualityos.storage.checkpoint.JpaRunCheckpointStore runCheckpointStore(
      com.qualityos.storage.checkpoint.RunCheckpointRepository repository,
      org.springframework.transaction.PlatformTransactionManager transactionManager) {
    return new com.qualityos.storage.checkpoint.JpaRunCheckpointStore(
        repository, transactionManager);
  }

  /** 030：试跑报告扩展行（与生产一致，由装配根显式创建而非组件扫描）。 */
  @Bean
  public com.qualityos.storage.preflight.JpaPreflightStore preflightStoreBean(
      com.qualityos.storage.preflight.PreflightRunRepository repository,
      org.springframework.transaction.PlatformTransactionManager transactionManager) {
    return new com.qualityos.storage.preflight.JpaPreflightStore(repository, transactionManager);
  }
}
