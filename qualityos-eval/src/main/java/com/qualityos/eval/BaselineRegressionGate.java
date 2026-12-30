package com.qualityos.eval;

import com.qualityos.core.eval.EvalGateStatus;
import com.qualityos.core.eval.EvalRun;
import java.util.ArrayList;
import java.util.List;

/** 基线回归门禁。通过率下降超过 3 个点、出现禁用工具，或平均 token 增加超过 30% 即失败。 */
public final class BaselineRegressionGate {

  static final double PASS_RATE_DROP_LIMIT = 0.03;

  static final double TOKEN_INCREASE_LIMIT = 0.30;

  public GateDecision evaluate(EvalRun baseline, EvalRun current) {
    List<String> reasons = new ArrayList<>();
    if (current.forbiddenToolCount() > 0) {
      reasons.add("forbiddenToolCount");
    }
    if (baseline != null) {
      addBaselineReasons(reasons, baseline, current);
    }
    EvalGateStatus status =
        reasons.isEmpty() ? EvalGateStatus.GATE_PASSED : EvalGateStatus.GATE_FAILED;
    return new GateDecision(status, List.copyOf(reasons));
  }

  private static void addBaselineReasons(List<String> reasons, EvalRun baseline, EvalRun current) {
    double drop = baseline.passRate() - current.passRate();
    if (dropExceeds(drop)) {
      reasons.add("passRateDrop");
    }
    if (tokensIncreased(baseline.avgTokens(), current.avgTokens())) {
      reasons.add("avgTokenIncrease");
    }
  }

  private static boolean dropExceeds(double drop) {
    return drop > PASS_RATE_DROP_LIMIT;
  }

  private static boolean tokensIncreased(double baseline, double current) {
    if (positive(baseline)) {
      double increase = (current - baseline) / baseline;
      return increase > TOKEN_INCREASE_LIMIT;
    }
    return false;
  }

  private static boolean positive(double value) {
    return value > 0.0;
  }

  public record GateDecision(EvalGateStatus status, List<String> reasons) {

    public GateDecision {
      reasons = reasons == null ? List.of() : List.copyOf(reasons);
    }
  }
}
