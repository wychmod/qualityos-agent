package com.qualityos.channel.cli;

import com.qualityos.core.context.ContextLoader;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.run.RunEventBus;
import com.qualityos.core.security.Principal;
import com.qualityos.core.terminal.ShortcutCommandRegistry;
import com.qualityos.core.terminal.WorkspacePathCompleter;
import com.qualityos.core.tool.ToolInvocationAuditor;

/** CLI 增强交互的可选协作者（026 / 051）。所有字段都可为空，空实现退化为 017 的逐行转交行为。 */
@edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
    value = {"EI_EXPOSE_REP", "EI_EXPOSE_REP2"},
    justification =
        "确认误报：本 record 是构造注入的协作者集合，成员均为框架管理的共享服务（运行协调器、事件总线、注册表等）；" + "只在对话循环内查询使用，不对调用方暴露其内部状态。")
public record CliChannelDependencies(
    RunCoordinator runCoordinator,
    RunEventBus runEventBus,
    WorkspacePathCompleter workspacePathCompleter,
    ShortcutCommandRegistry shortcutCommandRegistry,
    ProfileRegistry profileRegistry,
    ToolInvocationAuditor toolInvocationAuditor,
    Principal principal,
    ContextLoader contextLoader) {

  public CliChannelDependencies {
    principal = principal == null ? Principal.ANONYMOUS : principal;
  }

  /** 026 的 7 参兼容构造：无 Skill 绑定解析（051 前行为，`--skill` 会 fail-closed 拒绝）。 */
  public CliChannelDependencies(
      RunCoordinator runCoordinator,
      RunEventBus runEventBus,
      WorkspacePathCompleter workspacePathCompleter,
      ShortcutCommandRegistry shortcutCommandRegistry,
      ProfileRegistry profileRegistry,
      ToolInvocationAuditor toolInvocationAuditor,
      Principal principal) {
    this(
        runCoordinator,
        runEventBus,
        workspacePathCompleter,
        shortcutCommandRegistry,
        profileRegistry,
        toolInvocationAuditor,
        principal,
        null);
  }

  /** 仅保留 017 行为的最小依赖集。 */
  public static CliChannelDependencies minimal() {
    return new CliChannelDependencies(
        null, null, null, null, null, null, Principal.ANONYMOUS, null);
  }
}
