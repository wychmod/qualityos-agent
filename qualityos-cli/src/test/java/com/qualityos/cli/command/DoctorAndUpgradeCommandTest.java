package com.qualityos.cli.command;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.cli.QualityOsCli;
import com.qualityos.cli.update.CliInstallHome;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/** TC-Q12-04：验证 {@code qos-agent doctor} JSON 诊断输出与 {@code qos-agent upgrade --rollback} 命令入口。 */
class DoctorAndUpgradeCommandTest {

  private static final ObjectMapper JSON = new ObjectMapper();

  @Test
  @DisplayName("TC-Q12-04：doctor --output json 输出完整诊断字段且不含任何密钥明文")
  void doctorJsonOutputReportsManagedInstallAndRedactsSecrets(@TempDir Path tempDir)
      throws Exception {
    CliInstallHome home = new CliInstallHome(tempDir.resolve("cli-home"));
    home.ensureDirectories();
    Files.writeString(home.releaseJarPath("0.2.0"), "jar", StandardCharsets.UTF_8);
    home.writeCurrentPointer("releases/qualityos-boot-0.2.0.jar");
    home.writeManifest(
        new CliInstallHome.InstallManifest(
            "0.2.0",
            "stable",
            "wychmod/qualityos-agent",
            "releases/qualityos-boot-0.2.0.jar",
            null,
            "a".repeat(64),
            "2027-01-02T00:00:00Z"));

    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();
    CommandLine cmd =
        new CommandLine(new QualityOsCli())
            .setOut(new PrintWriter(out))
            .setErr(new PrintWriter(err));

    int exit = cmd.execute("doctor", "--home", home.root().toString(), "--output", "json");
    assertThat(exit).isZero();
    JsonNode node = JSON.readTree(out.toString());
    assertThat(node.path("healthy").asBoolean()).isTrue();
    assertThat(node.path("installMode").asText()).isEqualTo("managed");
    assertThat(node.path("activeJar").asText()).isEqualTo("releases/qualityos-boot-0.2.0.jar");
    assertThat(node.path("javaOk").asBoolean()).isTrue();
    assertThat(node.path("configuredEnvFlags").isObject()).isTrue();
    node.path("configuredEnvFlags")
        .fields()
        .forEachRemaining(entry -> assertThat(entry.getValue().isBoolean()).isTrue());
  }

  @Test
  @DisplayName("upgrade --rollback 命令行可原子回滚到上一个发行包")
  void upgradeRollbackCommandWorksEndToEnd(@TempDir Path tempDir) throws Exception {
    CliInstallHome home = new CliInstallHome(tempDir.resolve("cli-home"));
    home.ensureDirectories();
    Files.writeString(home.releaseJarPath("0.2.0"), "v020", StandardCharsets.UTF_8);
    Files.writeString(home.releaseJarPath("0.2.1"), "v021", StandardCharsets.UTF_8);
    home.writeCurrentPointer("releases/qualityos-boot-0.2.1.jar");
    home.writeManifest(
        new CliInstallHome.InstallManifest(
            "0.2.1",
            "stable",
            "wychmod/qualityos-agent",
            "releases/qualityos-boot-0.2.1.jar",
            "releases/qualityos-boot-0.2.0.jar",
            "b".repeat(64),
            "2027-01-02T00:00:00Z"));

    StringWriter out = new StringWriter();
    CommandLine cmd = new CommandLine(new QualityOsCli()).setOut(new PrintWriter(out));
    int exit =
        cmd.execute("upgrade", "--rollback", "--home", home.root().toString(), "--output", "json");
    assertThat(exit).isZero();
    JsonNode node = JSON.readTree(out.toString());
    assertThat(node.path("status").asText()).isEqualTo("ROLLED_BACK");
    assertThat(node.path("targetVersion").asText()).isEqualTo("0.2.0");
    assertThat(home.readCurrentPointer()).contains("releases/qualityos-boot-0.2.0.jar");
  }
}
