package com.qualityos.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.qualityos.core.eval.EvalCase;
import com.qualityos.core.schema.OutputSchemaSpec;
import com.qualityos.core.schema.QaSchemaCatalog;
import com.qualityos.core.schema.StructuredOutputValidationResult;
import com.qualityos.core.schema.StructuredOutputValidator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 用 {@code eval.judge_score.v1} 给一道题打裁判分。无法修复的输出记 {@code JUDGE_ERROR}，不伪造通过。 */
public final class LlmJudgeEvalScorer {

  public static final String SCORED = "SCORED";

  public static final String JUDGE_ERROR = "JUDGE_ERROR";

  public static final String SKIPPED = "SKIPPED";

  private static final Logger LOG = LoggerFactory.getLogger(LlmJudgeEvalScorer.class);

  private static final String SCHEMA = "eval.judge_score.v1";

  private final QaSchemaCatalog schemas;

  private final StructuredOutputValidator validator;

  private final JudgeModel model;

  public LlmJudgeEvalScorer(QaSchemaCatalog schemas, JudgeModel model) {
    this.schemas = schemas == null ? QaSchemaCatalog.shared() : schemas;
    this.validator = StructuredOutputValidator.shared();
    this.model = model;
  }

  public boolean enabled() {
    return model != null;
  }

  public JudgeOutcome judge(EvalCase evalCase, String outputJson) {
    return judge(evalCase, outputJson, null);
  }

  /**
   * 按指定裁判 Profile 执行一次语义打分。
   *
   * <p>生产装配的裁判模型会在 {@code judgeProfile} 与默认配置均为空时返回 {@code supports == false}（记 {@code
   * SKIPPED}，不产生额外模型调用）； 轻量测试直接注入 lambda {@link JudgeModel} 时 {@code supports} 默认返回 {@code
   * true}，既有测试行为不变。
   */
  public JudgeOutcome judge(EvalCase evalCase, String outputJson, String judgeProfile) {
    if (model == null
        || !model.supports(judgeProfile)
        || evalCase.rubricJson() == null
        || evalCase.rubricJson().isBlank()) {
      return JudgeOutcome.skipped();
    }
    OutputSchemaSpec spec = schemas.resolve(SCHEMA);
    String first = model.complete(judgeProfile, prompt(evalCase, outputJson, null));
    StructuredOutputValidationResult result = validator.validate(spec, first);
    if (!result.valid()) {
      String second =
          model.complete(judgeProfile, prompt(evalCase, outputJson, result.errors().toString()));
      result = validator.validate(spec, second);
    }
    if (!result.valid() || result.parsedJson() == null) {
      LOG.warn("裁判输出无法通过 {}：{}", SCHEMA, sanitize(first));
      return new JudgeOutcome(JUDGE_ERROR, null, first);
    }
    JsonNode score = result.parsedJson().path("overallScore");
    if (!score.isNumber()) {
      return new JudgeOutcome(JUDGE_ERROR, null, first);
    }
    return new JudgeOutcome(SCORED, score.asDouble(), result.parsedJson().toString());
  }

  private static String prompt(EvalCase evalCase, String outputJson, String repair) {
    StringBuilder builder = new StringBuilder();
    builder.append("按 eval.judge_score.v1 只返回 JSON。\n");
    builder.append("rubric=").append(evalCase.rubricJson()).append('\n');
    builder.append("output=").append(outputJson == null ? "" : outputJson).append('\n');
    if (repair != null) {
      builder.append("上次输出不合法，请修正：").append(repair);
    }
    return builder.toString();
  }

  private static String sanitize(String value) {
    return value == null ? "" : value.replaceAll("[\r\n]", "_");
  }

  /** 裁判模型。测试注入固定回复，生产由 boot 装配。 */
  @FunctionalInterface
  public interface JudgeModel {
    String complete(String prompt);

    /** 是否接受本次评测指定的 {@code judgeProfile}；默认接受以兼容无状态测试桩。 */
    default boolean supports(String judgeProfile) {
      return true;
    }

    /** 按指定 {@code judgeProfile} 调用裁判模型；默认退回单参 {@link #complete(String)}。 */
    default String complete(String judgeProfile, String prompt) {
      return complete(prompt);
    }
  }

  public record JudgeOutcome(String status, Double score, String detailsJson) {

    static JudgeOutcome skipped() {
      return new JudgeOutcome(SKIPPED, null, null);
    }
  }
}
