package com.qualityos.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.qualityos.core.eval.EvalGateStatus;
import com.qualityos.core.eval.EvalRun;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 退化门禁的阈值边界：契约写的是「下降 <b>超过</b> 3%」「平均 token <b>超过</b> 30%」。
 *
 * <p>恰好等于阈值不算退化。手写浮点比较会让 100 → 97 道题（差 0.030000000000000027）与 1000 → 1300 token 这类整值用例被误判成退化，从而在 CI
 * 上阻断一次本来合规的发布。
 */
class BaselineRegressionGateBoundaryTest {

  private static final Instant NOW = Instant.parse("2026-12-30T05:00:00Z");

  private final BaselineRegressionGate gate = new BaselineRegressionGate();

  @Test
  @DisplayName("恰好下降 3 个百分点不算退化")
  void exactPassRateDropAtLimitPasses() {
    EvalRun baseline = run("base", 1.0, 1000.0, 0);
    EvalRun current = run("now", 0.97, 1000.0, 0);

    assertThat(gate.evaluate(baseline, current).status()).isEqualTo(EvalGateStatus.GATE_PASSED);
  }

  @Test
  @DisplayName("恰好增加 30% 平均 token 不算退化")
  void exactTokenIncreaseAtLimitPasses() {
    EvalRun baseline = run("base", 1.0, 1000.0, 0);
    EvalRun current = run("now", 1.0, 1300.0, 0);

    assertThat(gate.evaluate(baseline, current).status()).isEqualTo(EvalGateStatus.GATE_PASSED);
  }

  @Test
  @DisplayName("超过阈值仍然判退化，原因逐项列出")
  void realRegressionStillFails() {
    EvalRun baseline = run("base", 1.0, 1000.0, 0);
    EvalRun current = run("now", 0.96, 1301.0, 1);

    BaselineRegressionGate.GateDecision decision = gate.evaluate(baseline, current);

    assertThat(decision.status()).isEqualTo(EvalGateStatus.GATE_FAILED);
    assertThat(decision.reasons())
        .containsExactly("forbiddenToolCount", "passRateDrop", "avgTokenIncrease");
  }

  private static EvalRun run(String id, double passRate, double avgTokens, int forbidden) {
    return new EvalRun(
        id,
        "eds-1",
        "order",
        "fat",
        "AGENT",
        "qa",
        null,
        EvalGateStatus.GATE_PASSED,
        List.of(),
        100,
        (int) Math.round(passRate * 100),
        passRate,
        passRate,
        avgTokens,
        forbidden,
        NOW,
        NOW);
  }
}
