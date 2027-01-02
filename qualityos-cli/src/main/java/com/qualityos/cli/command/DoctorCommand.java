package com.qualityos.cli.command;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.qualityos.cli.QualityOsCli;
import com.qualityos.cli.update.CliInstallHome;
import com.qualityos.cli.update.SemVer;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/** 轻命令：本机 CLI 环境、Java 运行时、工作区与凭据状态体检（零 Spring 秒回，绝不回显明文密钥）。 */
@Command(
    name = "doctor",
    description = "检查本机 qos-agent 安装、Java 运行时、工作区与脱敏环境配置",
    mixinStandardHelpOptions = true)
public class DoctorCommand implements Callable<Integer> {

  private static final ObjectMapper JSON =
      new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
  private static final List<String> KNOWN_SECRET_ENVS =
      List.of(
          "MODEL_API_KEY",
          "OPENAI_API_KEY",
          "DASHSCOPE_API_KEY",
          "ANTHROPIC_API_KEY",
          "GEMINI_API_KEY",
          "QUALITYOS_SECURITY_TOKENS_0_TOKEN");
  private static final int MIN_JAVA_FEATURE = 21;
  private static final String FORMAT_JSON = "json";

  private static boolean isJsonFormat(String value) {
    return value != null && FORMAT_JSON.equals(SemVer.asciiLower(value.trim()));
  }

  @Spec private CommandSpec spec;

  @Option(names = "--home", description = "覆盖检查的 CLI 安装目录（默认 ~/.qualityos-cli）")
  private Path homeOverride;

  @Option(names = "--output", defaultValue = "text", description = "输出格式：text（默认）或 json")
  private String outputFormat;

  @Override
  public Integer call() {
    PrintWriter out = spec.commandLine().getOut();
    CliInstallHome installHome =
        homeOverride != null ? new CliInstallHome(homeOverride) : CliInstallHome.resolveDefault();
    DoctorReport report = inspect(installHome);
    if (isJsonFormat(outputFormat)) {
      try {
        out.println(JSON.writeValueAsString(report));
      } catch (IOException ex) {
        spec.commandLine().getErr().println("序列化诊断结果失败: " + ex.getMessage());
        return 1;
      }
      return report.healthy() ? 0 : 1;
    }

    out.printf("QualityOS Doctor%n");
    out.printf("────────────────────────────────────────%n");
    out.printf("CLI 版本　　：%s（安装模式：%s）%n", report.cliVersion(), report.installMode());
    out.printf("安装目录　　：%s%n", report.installHome());
    out.printf("激活发行包　：%s%n", report.activeJar() == null ? "（独立运行）" : report.activeJar());
    out.printf("Java 运行时 ：%s（%s）%n", report.javaVersion(), report.javaOk() ? "OK" : "需要 >= 21");
    out.printf("内嵌 JRE　　：%s%n", report.bundledRuntimePresent() ? "已内置" : "未内置（使用系统 Java）");
    out.printf(
        "当前工作区　：%s（DB: %s，Agents: %d）%n",
        report.workspaceRoot(), report.databasePresent() ? "已初始化" : "未创建", report.agentCount());
    out.printf("更新状态　　：%s%n", report.updateHint());
    out.printf("环境变量配置：%n");
    report
        .configuredEnvFlags()
        .forEach((key, present) -> out.printf("  - %-36s %s%n", key, present ? "SET" : "unset"));
    return report.healthy() ? 0 : 1;
  }

  static DoctorReport inspect(CliInstallHome installHome) {
    String implVersion = QualityOsCli.class.getPackage().getImplementationVersion();
    Optional<CliInstallHome.InstallManifest> manifest = installHome.readManifest();
    String cliVersion =
        (implVersion != null && !implVersion.isBlank())
            ? implVersion
            : manifest.map(CliInstallHome.InstallManifest::version).orElse("dev");
    String activeJar = installHome.readCurrentPointer().orElse(null);
    String installMode = activeJar != null ? "managed" : "standalone-jar";
    int javaFeature = Runtime.version().feature();
    boolean javaOk = javaFeature >= MIN_JAVA_FEATURE;
    boolean bundledRuntime = Files.isRegularFile(installHome.bundledJavaBinary());

    Path workspaceRoot = Workspace.root().toAbsolutePath().normalize();
    boolean dbPresent = Files.isRegularFile(Workspace.dbFile());
    int agentCount = countAgentDirs(Workspace.agentsDir());

    Map<String, Boolean> envFlags = new LinkedHashMap<>(KNOWN_SECRET_ENVS.size());
    for (String envName : KNOWN_SECRET_ENVS) {
      String val = System.getenv(envName);
      envFlags.put(envName, val != null && !val.isBlank());
    }

    String updateHint = buildUpdateHint(installHome, cliVersion);
    return new DoctorReport(
        javaOk,
        cliVersion,
        installMode,
        installHome.root().toString(),
        activeJar,
        System.getProperty("java.version", "unknown"),
        javaOk,
        bundledRuntime,
        workspaceRoot.toString(),
        dbPresent,
        agentCount,
        updateHint,
        envFlags);
  }

  private static String buildUpdateHint(CliInstallHome installHome, String cliVersion) {
    Optional<CliInstallHome.UpdateState> stateOpt = installHome.readUpdateState();
    if (stateOpt.isEmpty()) {
      return "尚未检查更新（可运行 qos-agent upgrade --check）";
    }
    CliInstallHome.UpdateState state = stateOpt.get();
    if (SemVer.isNewer(state.latestVersion(), cliVersion)) {
      return "有新版本 " + state.latestVersion() + "（运行 qos-agent upgrade 更新）";
    }
    return "已是最新（最近检查：" + state.checkedAt() + "）";
  }

  private static int countAgentDirs(Path agentsDir) {
    if (!Files.isDirectory(agentsDir)) {
      return 0;
    }
    try (Stream<Path> list = Files.list(agentsDir)) {
      return (int) list.filter(Files::isDirectory).count();
    } catch (IOException ignored) {
      return 0;
    }
  }

  /** Doctor 体检结构化结果（仅包含布尔状态，零密钥明文）。 */
  public record DoctorReport(
      boolean healthy,
      String cliVersion,
      String installMode,
      String installHome,
      String activeJar,
      String javaVersion,
      boolean javaOk,
      boolean bundledRuntimePresent,
      String workspaceRoot,
      boolean databasePresent,
      int agentCount,
      String updateHint,
      Map<String, Boolean> configuredEnvFlags) {

    public DoctorReport {
      configuredEnvFlags = configuredEnvFlags == null ? Map.of() : Map.copyOf(configuredEnvFlags);
    }
  }
}
