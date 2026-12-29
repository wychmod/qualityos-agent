package q05support;

import com.fasterxml.jackson.databind.JsonNode;
import com.qualityos.core.tool.QualityTool;
import com.qualityos.core.tool.ToolExecutionAttributes;
import com.qualityos.core.tool.ToolResult;

/**
 * 只读探针工具（PRD-Q05 验收专用）。
 *
 * <p>它的存在是为了让「12 轮连续只读调用」成为可能，同时保证 021 的并行调度不会介入：单工具、只读、可并行——三轮里 {@code ReActLoop}
 * 一次只派一个调用，因此每轮恰好一条审计。
 *
 * <p>返回固定文本，便于脚本化模型用 {@code Tool[echo_probe]:} 前缀计数已完成的轮数。
 */
final class EchoProbeTool implements QualityTool {

  /** 工具名（与脚本化模型里的调用名一致）。 */
  static final String NAME = "echo_probe";

  @Override
  public String getName() {
    return NAME;
  }

  @Override
  public String getDescription() {
    return "只读探针：回显入参，用于验证长轮次异步运行";
  }

  @Override
  public String getInputSchema() {
    return "{\"type\":\"object\",\"properties\":{\"probe\":{\"type\":\"string\"}},\"required\":[\"probe\"]}";
  }

  /** 只读、可并行、无副作用：021 的并行调度把它归入只读批。 */
  @Override
  public ToolExecutionAttributes executionAttributes() {
    return ToolExecutionAttributes.READ_ONLY_PARALLEL;
  }

  @Override
  public ToolResult execute(JsonNode input) {
    String probe = input == null ? "" : input.path("probe").asText("");
    return ToolResult.success("probe-ok:" + probe);
  }
}
