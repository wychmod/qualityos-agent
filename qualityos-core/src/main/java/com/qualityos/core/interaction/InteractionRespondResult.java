package com.qualityos.core.interaction;

import com.qualityos.core.run.RunStatus;

/** 提交决定后的结果。 */
public record InteractionRespondResult(
    RunInteraction interaction,
    boolean idempotentReplay,
    RunStatus runStatus,
    boolean resumeScheduled) {}
