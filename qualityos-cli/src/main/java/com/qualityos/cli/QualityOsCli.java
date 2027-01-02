package com.qualityos.cli;

import com.qualityos.cli.command.ChatCommand;
import com.qualityos.cli.command.DoctorCommand;
import com.qualityos.cli.command.EvalCommand;
import com.qualityos.cli.command.GatewayCommand;
import com.qualityos.cli.command.InitCommand;
import com.qualityos.cli.command.KbCommand;
import com.qualityos.cli.command.McpCommand;
import com.qualityos.cli.command.PersonaCommand;
import com.qualityos.cli.command.ProfileCommand;
import com.qualityos.cli.command.ProviderListCommand;
import com.qualityos.cli.command.RunCommand;
import com.qualityos.cli.command.ServeCommand;
import com.qualityos.cli.command.SessionListCommand;
import com.qualityos.cli.command.StatusCommand;
import com.qualityos.cli.command.ToolListCommand;
import com.qualityos.cli.command.UpgradeCommand;
import com.qualityos.cli.command.WorkflowCommand;
import com.qualityos.cli.update.CliInstallHome;
import com.qualityos.cli.update.SemVer;
import java.io.PrintWriter;
import java.util.Optional;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.IVersionProvider;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

/**
 * QualityOS 命令行主入口（技术方案 §8.7）：整个程序的 {@code main}，纯 Picocli、不含 Spring。
 *
 * <p>叶命令（§8.7 展开口径）：三种运行模式 chat/serve/gateway，查看类 status / doctor / profile list·create·show·delete
 * / provider list / tool list / session list，起项目 init，自更新 upgrade，单次运行 run 与评测 eval，以及知识库组 {@code
 * kb list·create·import·search·rebuild·delete} 与工作流组 {@code workflow run}。轻命令零 Spring
 * 秒回，重命令（chat/serve/gateway/run/eval/kb/workflow）在各自 {@code run()} 内自启动 {@link QualityOsRuntime}。
 *
 * <p>可执行 fat JAR 由 qualityos-boot 产出，其 {@code mainClass} 即本类（AGENTS.md「boot 产出 fat JAR」不变）。
 */
@Command(
    name = "qos-agent",
    mixinStandardHelpOptions = true,
    versionProvider = QualityOsCli.VersionProvider.class,
    description = "QualityOS 命令行入口",
    subcommands = {
      ChatCommand.class,
      ServeCommand.class,
      GatewayCommand.class,
      InitCommand.class,
      StatusCommand.class,
      DoctorCommand.class,
      UpgradeCommand.class,
      ProfileCommand.class,
      PersonaCommand.class,
      ProviderListCommand.class,
      ToolListCommand.class,
      SessionListCommand.class,
      KbCommand.class,
      RunCommand.class,
      EvalCommand.class,
      WorkflowCommand.class,
      McpCommand.class
    })
public class QualityOsCli implements Runnable {

  private static final String ENV_NO_UPDATE_CHECK = "QUALITYOS_NO_UPDATE_CHECK";
  private static final String FLAG_DISABLED = "1";
  private static final String CMD_UPGRADE = "upgrade";

  @Spec private CommandSpec spec;

  public static void main(String[] args) {
    int exitCode = new CommandLine(new QualityOsCli()).execute(args);
    maybePrintCachedUpdateNotice(args);
    System.exit(exitCode);
  }

  private static void maybePrintCachedUpdateNotice(String[] args) {
    if (FLAG_DISABLED.equals(System.getenv(ENV_NO_UPDATE_CHECK))) {
      return;
    }
    if (args != null && args.length > 0 && CMD_UPGRADE.equals(args[0])) {
      return;
    }
    String current = QualityOsCli.class.getPackage().getImplementationVersion();
    if (current == null || current.isBlank()) {
      return;
    }
    Optional<CliInstallHome.UpdateState> state = CliInstallHome.resolveDefault().readUpdateState();
    if (state.isPresent() && SemVer.isNewer(state.get().latestVersion(), current)) {
      System.err.printf(
          "提示：发现 QualityOS CLI 新版本 %s（当前 %s），运行 qos-agent upgrade 即可更新。%n",
          state.get().latestVersion(), current);
    }
  }

  @Override
  public void run() {
    PrintWriter out = spec.commandLine().getOut();
    for (String line : spec.version()) {
      out.println(line);
    }
    out.println("运行 qos-agent --help 查看可用命令。");
    out.flush();
  }

  static class VersionProvider implements IVersionProvider {

    @Override
    public String[] getVersion() {
      String version = QualityOsCli.class.getPackage().getImplementationVersion();
      return new String[] {"QualityOS " + (version != null ? version : "dev")};
    }
  }
}
