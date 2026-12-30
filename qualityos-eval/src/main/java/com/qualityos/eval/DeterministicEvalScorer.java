package com.qualityos.eval;

import com.qualityos.core.eval.EvalCase;
import com.qualityos.core.eval.EvalCaseScore;
import com.qualityos.core.eval.EvalScorer;
import com.qualityos.core.provider.Usage;
import com.qualityos.core.run.RunAuditReader;
import com.qualityos.core.run.RunAuditReader.LlmCallAuditRecord;
import com.qualityos.core.run.RunAuditReader.RunAuditSnapshot;
import com.qualityos.core.run.RunAuditReader.ToolInvocationAuditRecord;
import com.qualityos.core.schema.OutputSchemaSpec;
import com.qualityos.core.schema.QaSchemaCatalog;
import com.qualityos.core.schema.StructuredOutputValidationResult;
import com.qualityos.core.schema.StructuredOutputValidator;
import java.util.ArrayList;
import java.util.List;

/** 只根据 {@code llm_calls} 与 {@code tool_invocations} 打分。同一条审计再评一次，分数不变。 */
public final class DeterministicEvalScorer implements EvalScorer {

  private static final String REAL_MODE = "REAL";

  private static final double PASS_SCORE = 1.0;

  private static final double FAIL_SCORE = 0.0;

  private final RunAuditReader audits;

  private final QaSchemaCatalog schemas;

  private final StructuredOutputValidator validator;

  public DeterministicEvalScorer(RunAuditReader audits, QaSchemaCatalog schemas) {
    this.audits = audits;
    this.schemas = schemas == null ? QaSchemaCatalog.shared() : schemas;
    this.validator = StructuredOutputValidator.shared();
  }

  public EvalCaseScore score(
      EvalCase evalCase, String childRunId, String outputJson, long durationMs) {
    return score(evalCase, List.of(), childRunId, outputJson, durationMs);
  }

  /**
   * 按多份审计轨迹打分。
   *
   * <p>工作流目标的模型调用与工具调用落在各 Agent 节点子运行上，{@code childRunId} 只对应评测为这道题生成的标识， 只查它永远读到空轨迹：token 恒 0（平均
   * token 门禁失效）、必调工具恒未命中、<b>禁调工具违规恒 0</b>。 这里把每份轨迹的令牌求和、工具行拼接后按同一套规则判定，结果与轨迹顺序无关。
   */
  @Override
  public EvalCaseScore score(
      EvalCase evalCase,
      List<String> auditRunIds,
      String childRunId,
      String outputJson,
      long durationMs) {
    RunAuditSnapshot snapshot = readAll(auditRunIds, childRunId);
    List<String> reasons = new ArrayList<>();
    boolean schemaValid = schemaValid(evalCase, outputJson, reasons);
    int tokens = totalTokens(snapshot);
    boolean requiredHit = requiredToolsHit(evalCase, snapshot, reasons);
    int forbidden = forbiddenViolations(evalCase, snapshot);
    if (forbidden > 0) {
      reasons.add("forbiddenTools");
    }
    boolean withinTokens = withinTokens(evalCase, tokens);
    if (!withinTokens) {
      reasons.add("maxTokens");
    }
    boolean withinLatency = withinLatency(evalCase, durationMs);
    if (!withinLatency) {
      reasons.add("maxLatencyMs");
    }
    boolean passed = schemaValid && requiredHit && forbidden == 0 && withinTokens && withinLatency;
    double score = passed ? PASS_SCORE : FAIL_SCORE;
    return new EvalCaseScore(
        passed, score, schemaValid, requiredHit, forbidden, tokens, durationMs, reasons);
  }

  private RunAuditSnapshot readAll(List<String> auditRunIds, String childRunId) {
    List<String> ids = new ArrayList<>();
    if (childRunId != null && !childRunId.isBlank()) {
      ids.add(childRunId);
    }
    if (auditRunIds != null) {
      for (String id : auditRunIds) {
        if (id != null && !id.isBlank() && !ids.contains(id)) {
          ids.add(id);
        }
      }
    }
    if (ids.size() <= 1) {
      return read(childRunId);
    }
    List<LlmCallAuditRecord> calls = new ArrayList<>();
    List<ToolInvocationAuditRecord> tools = new ArrayList<>();
    for (String id : ids) {
      RunAuditSnapshot part = read(id);
      if (part.llmCalls() != null) {
        calls.addAll(part.llmCalls());
      }
      if (part.toolInvocations() != null) {
        tools.addAll(part.toolInvocations());
      }
    }
    return new RunAuditSnapshot(childRunId, calls, tools);
  }

  private RunAuditSnapshot read(String childRunId) {
    if (audits == null || childRunId == null || childRunId.isBlank()) {
      return new RunAuditSnapshot(childRunId, List.of(), List.of());
    }
    RunAuditSnapshot snapshot = audits.readByRunId(childRunId);
    if (snapshot == null) {
      return new RunAuditSnapshot(childRunId, List.of(), List.of());
    }
    return snapshot;
  }

  private boolean schemaValid(EvalCase evalCase, String outputJson, List<String> reasons) {
    if (evalCase.expectedSchema() == null || evalCase.expectedSchema().isBlank()) {
      return true;
    }
    OutputSchemaSpec spec = schemas.resolve(evalCase.expectedSchema());
    StructuredOutputValidationResult result = validator.validate(spec, outputJson);
    if (result.valid()) {
      return true;
    }
    reasons.add("schema");
    return false;
  }

  private static int totalTokens(RunAuditSnapshot snapshot) {
    int sum = 0;
    List<LlmCallAuditRecord> calls = snapshot.llmCalls();
    if (calls == null) {
      return 0;
    }
    for (LlmCallAuditRecord call : calls) {
      sum = sum + tokensOf(call.usage());
    }
    return sum;
  }

  private static int tokensOf(Usage usage) {
    if (usage == null) {
      return 0;
    }
    return value(usage.promptTokens()) + value(usage.completionTokens());
  }

  private static int value(Integer tokens) {
    return tokens == null ? 0 : tokens;
  }

  private static boolean requiredToolsHit(
      EvalCase evalCase, RunAuditSnapshot snapshot, List<String> reasons) {
    for (String name : evalCase.requiredTools()) {
      if (!hit(snapshot, name)) {
        reasons.add("requiredTools");
        return false;
      }
    }
    return true;
  }

  private static boolean hit(RunAuditSnapshot snapshot, String name) {
    List<ToolInvocationAuditRecord> tools = snapshot.toolInvocations();
    if (tools == null) {
      return false;
    }
    for (ToolInvocationAuditRecord record : tools) {
      if (matched(record, name)) {
        return true;
      }
    }
    return false;
  }

  private static boolean matched(ToolInvocationAuditRecord record, String name) {
    if (record == null || !name.equals(record.toolName())) {
      return false;
    }
    if (!record.success()) {
      return false;
    }
    return REAL_MODE.equals(record.executionMode());
  }

  private static int forbiddenViolations(EvalCase evalCase, RunAuditSnapshot snapshot) {
    List<ToolInvocationAuditRecord> tools = snapshot.toolInvocations();
    if (tools == null) {
      return 0;
    }
    int count = 0;
    for (ToolInvocationAuditRecord record : tools) {
      if (record != null && evalCase.forbiddenTools().contains(record.toolName())) {
        count = count + 1;
      }
    }
    return count;
  }

  private static boolean withinTokens(EvalCase evalCase, int tokens) {
    if (evalCase.maxTokens() == null) {
      return true;
    }
    return tokens <= evalCase.maxTokens();
  }

  private static boolean withinLatency(EvalCase evalCase, long durationMs) {
    if (evalCase.maxLatencyMs() == null) {
      return true;
    }
    return durationMs <= evalCase.maxLatencyMs();
  }
}
