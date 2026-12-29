package com.qualityos.boot.workflow;

import com.qualityos.core.run.RunCoordinator;
import com.qualityos.workflow.WorkflowChildRunCanceller;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;

/** 取消工作流拉起的子运行。子运行尚未受理时协调器会抛异常，这里只记调试日志。 */
@Component
@ConditionalOnBean(RunCoordinator.class)
public final class RunCoordinatorChildCanceller implements WorkflowChildRunCanceller {

  private static final Logger LOG = LoggerFactory.getLogger(RunCoordinatorChildCanceller.class);

  private final RunCoordinator runs;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：RunCoordinator 是注入的共享协作者，本类不返回它。" + "撤销条件：新增暴露该字段的 getter。")
  public RunCoordinatorChildCanceller(RunCoordinator runs) {
    this.runs = runs;
  }

  @Override
  public void cancel(String childRunId) {
    try {
      runs.cancel(childRunId);
    } catch (RuntimeException failure) {
      LOG.debug("workflow child cancel failed: {}", safe(failure.getMessage()));
    }
  }

  private static String safe(String value) {
    if (value == null) {
      return "";
    }
    return value.replaceAll("[\r\n]", "_");
  }
}
