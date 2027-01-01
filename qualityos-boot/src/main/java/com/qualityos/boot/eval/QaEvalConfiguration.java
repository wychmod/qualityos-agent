package com.qualityos.boot.eval;

import com.qualityos.core.agent.AgentService;
import com.qualityos.core.eval.EvalDatasetStore;
import com.qualityos.core.eval.EvalEngine;
import com.qualityos.core.eval.EvalRunStore;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.provider.ProviderService;
import com.qualityos.core.run.RunAuditReader;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.schema.QaSchemaCatalog;
import com.qualityos.core.workflow.WorkflowEngine;
import com.qualityos.eval.DeterministicEvalScorer;
import com.qualityos.eval.LlmJudgeEvalScorer;
import com.qualityos.eval.QaEvalEngineImpl;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * 持久化评测装配。没有 {@link EvalDatasetStore} 的局部测试上下文不会创建这些 Bean。
 *
 * <p>和 059 的 {@code EvalConfiguration} 不是同一个类。裁判模型缺省时题目只做确定性评分。
 */
@Configuration
@ConditionalOnBean(EvalDatasetStore.class)
public class QaEvalConfiguration {

  @Bean
  public EvalEngine qaEvalEngine(
      EvalDatasetStore datasets,
      EvalRunStore runs,
      RunAuditReader audits,
      ObjectProvider<AgentService> agents,
      ObjectProvider<WorkflowEngine> workflows,
      ObjectProvider<RunCoordinator> coordinators,
      ObjectProvider<ProfileRegistry> profiles,
      ObjectProvider<ProviderService> providers,
      ObjectProvider<LlmJudgeEvalScorer.JudgeModel> judges,
      com.qualityos.boot.run.RunProperties runProperties,
      Environment environment) {
    int concurrency = environment.getProperty("qualityos.eval.concurrency", Integer.class, 1);
    String defaultJudgeProfile = environment.getProperty("qualityos.eval.judge-profile");
    QaSchemaCatalog schemas = QaSchemaCatalog.shared();
    LlmJudgeEvalScorer.JudgeModel judgeModel =
        judges.getIfAvailable(
            () -> new ProviderJudgeModel(profiles, providers, schemas, defaultJudgeProfile));
    return new QaEvalEngineImpl(
        datasets,
        runs,
        new DeterministicEvalScorer(audits, schemas),
        new LlmJudgeEvalScorer(schemas, judgeModel),
        new SpringEvalCaseExecutor(
            agents, workflows, coordinators, runProperties.maxAsyncTimeoutSeconds()),
        concurrency);
  }
}
