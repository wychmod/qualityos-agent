package com.qualityos.cli.command;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.qualityos.cli.QualityOsCli;
import com.qualityos.cli.update.CliInstallHome;
import com.qualityos.cli.update.CliReleaseUpdater;
import com.qualityos.cli.update.SemVer;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * 轻命令：安全自更新或回滚本地 {@code qos-agent} CLI（零 Spring 秒回）。
 *
 * <p>通过 {@code SHA256SUMS} 强校验与 {@code lib/current.txt} 原子指针切换实现跨平台无锁升级，绝不触碰任何项目工作区。
 */
@Command(
    name = "upgrade",
    description = "检查、自动更新或回滚本地 qos-agent CLI",
    mixinStandardHelpOptions = true)
public class UpgradeCommand implements Callable<Integer> {

  private static final ObjectMapper JSON =
      new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
  private static final String FORMAT_JSON = "json";

  private static boolean isJsonFormat(String value) {
    return value != null && FORMAT_JSON.equals(SemVer.asciiLower(value.trim()));
  }

  @Spec private CommandSpec spec;

  @Option(names = "--check", description = "仅检查是否有新版本，不修改本地安装")
  private boolean checkOnly;

  @Option(names = "--channel", description = "更新通道：stable（默认）或 nightly")
  private String channel;

  @Option(
      names = {"--to", "--target-version"},
      description = "安装指定版本（例如 0.3.0 或 v0.3.0）")
  private String targetVersion;

  @Option(names = "--repo", description = "自定义 GitHub 仓库（默认 wychmod/qualityos-agent）")
  private String repo;

  @Option(names = "--api-base", description = "自定义 Release API 基础地址（用于内网镜像或测试）")
  private String apiBase;

  @Option(names = "--home", description = "覆盖本地 CLI 安装目录（默认 ~/.qualityos-cli）")
  private Path homeOverride;

  @Option(names = "--rollback", description = "原子回滚到上一个已安装的历史版本")
  private boolean rollback;

  @Option(names = "--force", description = "即使当前已是最新版本也强制重新下载并安装")
  private boolean force;

  @Option(names = "--output", defaultValue = "text", description = "输出格式：text（默认）或 json")
  private String outputFormat;

  @Override
  public Integer call() {
    PrintWriter out = spec.commandLine().getOut();
    PrintWriter err = spec.commandLine().getErr();
    try {
      CliInstallHome installHome =
          homeOverride != null ? new CliInstallHome(homeOverride) : CliInstallHome.resolveDefault();
      String effectiveRepo = resolveRepo(installHome);
      String effectiveChannel = resolveChannel(installHome);
      String effectiveApiBase =
          (apiBase == null || apiBase.isBlank()) ? CliReleaseUpdater.DEFAULT_API_BASE : apiBase;
      String currentVersion = resolveCurrentVersion(installHome);

      CliReleaseUpdater updater =
          new CliReleaseUpdater(installHome, effectiveRepo, effectiveApiBase);

      CliReleaseUpdater.UpgradeOutcome outcome;
      if (rollback) {
        outcome = updater.rollback(currentVersion);
      } else if (checkOnly) {
        outcome = updater.check(currentVersion, effectiveChannel, targetVersion);
      } else {
        outcome = updater.upgrade(currentVersion, effectiveChannel, targetVersion, force);
      }

      renderOutcome(out, outcome);
      return 0;
    } catch (IOException | InterruptedException | IllegalArgumentException ex) {
      if (ex instanceof InterruptedException) {
        Thread.currentThread().interrupt();
      }
      if (isJsonFormat(outputFormat)) {
        try {
          out.println(
              JSON.writeValueAsString(
                  new CliReleaseUpdater.UpgradeOutcome(
                      "ERROR",
                      resolveCurrentVersion(CliInstallHome.resolveDefault()),
                      targetVersion,
                      channel,
                      null,
                      null,
                      null,
                      ex.getMessage())));
        } catch (IOException ignored) {
          err.println("升级失败: " + ex.getMessage());
        }
      } else {
        err.println("升级失败: " + ex.getMessage());
      }
      return 1;
    }
  }

  private String resolveRepo(CliInstallHome home) {
    if (repo != null && !repo.isBlank()) {
      return repo.trim();
    }
    String envRepo = System.getenv("QUALITYOS_UPDATE_REPO");
    if (envRepo != null && !envRepo.isBlank()) {
      return envRepo.trim();
    }
    return home.readManifest()
        .map(CliInstallHome.InstallManifest::repo)
        .filter(r -> r != null && !r.isBlank())
        .orElse(CliReleaseUpdater.DEFAULT_REPO);
  }

  private String resolveChannel(CliInstallHome home) {
    if (channel != null && !channel.isBlank()) {
      return channel.trim();
    }
    return home.readManifest()
        .map(CliInstallHome.InstallManifest::channel)
        .filter(c -> c != null && !c.isBlank())
        .orElse(CliReleaseUpdater.CHANNEL_STABLE);
  }

  private static String resolveCurrentVersion(CliInstallHome home) {
    String implVersion = QualityOsCli.class.getPackage().getImplementationVersion();
    if (implVersion != null && !implVersion.isBlank()) {
      return implVersion;
    }
    return home.readManifest()
        .map(CliInstallHome.InstallManifest::version)
        .filter(v -> v != null && !v.isBlank())
        .orElse("dev");
  }

  private void renderOutcome(PrintWriter out, CliReleaseUpdater.UpgradeOutcome outcome)
      throws IOException {
    if (isJsonFormat(outputFormat)) {
      out.println(JSON.writeValueAsString(outcome));
      return;
    }
    out.printf("状态　　：%s%n", outcome.status());
    out.printf("当前版本：%s%n", outcome.currentVersion());
    out.printf("目标版本：%s（通道：%s）%n", outcome.targetVersion(), outcome.channel());
    if (outcome.activeJar() != null) {
      out.printf("激活包　：%s%n", outcome.activeJar());
    }
    if (outcome.sha256() != null) {
      out.printf("SHA-256 ：%s%n", outcome.sha256());
    }
    if (outcome.releaseUrl() != null && !outcome.releaseUrl().isBlank()) {
      out.printf("发布页　：%s%n", outcome.releaseUrl());
    }
    out.printf("说明　　：%s%n", outcome.message());
  }
}
