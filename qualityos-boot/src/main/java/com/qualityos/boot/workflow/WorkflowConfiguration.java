package com.qualityos.boot.workflow;

import com.qualityos.core.filechange.FileRollbackService;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.schema.QaSchemaCatalog;
import com.qualityos.core.tool.ToolExecutor;
import com.qualityos.core.webhook.WebhookDeliveryStore;
import com.qualityos.core.webhook.WebhookUrlValidator;
import com.qualityos.core.workflow.WorkflowEngine;
import com.qualityos.core.workflow.WorkflowStore;
import com.qualityos.workflow.BuiltinWorkflowCatalog;
import com.qualityos.workflow.DefaultWorkflowEngine;
import com.qualityos.workflow.WorkflowAgentInvoker;
import com.qualityos.workflow.WorkflowChildRunCanceller;
import com.qualityos.workflow.WorkflowDocuments;
import com.qualityos.workflow.WorkflowGraphValidator;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 工作流引擎装配。没有 {@link WorkflowStore} 的局部测试上下文不会创建这些 Bean。
 *
 * <p>内置模板只做结构校验，不要求 qa-* Profile 已经注册。
 */
@Configuration
@ConditionalOnBean(WorkflowStore.class)
public class WorkflowConfiguration {

  @Bean(destroyMethod = "close")
  public WorkflowEngine workflowEngine(
      WorkflowStore store,
      ObjectProvider<ToolExecutor> tools,
      ObjectProvider<WorkflowAgentInvoker> agents,
      ObjectProvider<WorkflowChildRunCanceller> canceller,
      ObjectProvider<FileRollbackService> rollback,
      ObjectProvider<WebhookDeliveryStore> webhooks,
      ObjectProvider<WebhookUrlValidator> webhookValidator,
      ObjectProvider<ProfileRegistry> profiles,
      ObjectProvider<Clock> clock) {
    WorkflowGraphValidator validator =
        new WorkflowGraphValidator(profiles.getIfAvailable(), QaSchemaCatalog.shared());
    DefaultWorkflowEngine engine =
        new DefaultWorkflowEngine(
            store,
            new WorkflowDocuments(),
            validator,
            tools.getIfAvailable(),
            agents.getIfAvailable(),
            canceller.getIfAvailable(),
            rollback.getIfAvailable(),
            webhooks.getIfAvailable(),
            webhookValidator.getIfAvailable(),
            clock.getIfAvailable(Clock::systemUTC));
    new BuiltinWorkflowCatalog().install(engine, store);
    return engine;
  }
}
