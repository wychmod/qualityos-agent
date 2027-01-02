package com.qualityos.cli.update;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** TC-Q12-01..03：SemVer 比较、安全 URL/版本校验、本地回环升级 + SHA-256 校验与原子回滚。 */
class CliReleaseUpdaterTest {

  @Test
  @DisplayName("TC-Q12-01：SemVer 比较与安全版本校验拒绝路径穿越")
  void semVerComparisonAndSafeTokenValidation() {
    assertThat(SemVer.isNewer("0.2.1", "0.2.0")).isTrue();
    assertThat(SemVer.isNewer("v0.3.0", "0.2.9")).isTrue();
    assertThat(SemVer.isNewer("0.2.0", "0.2.0")).isFalse();
    assertThat(SemVer.isNewer("0.2.0-nightly.1", "0.2.0")).isFalse();
    assertThat(SemVer.isNewer("0.2.0", "0.2.0-nightly.1")).isTrue();
    assertThat(SemVer.isNewer("0.2.1", "dev")).isTrue();

    assertThat(SemVer.requireSafeVersionToken("v0.2.1")).isEqualTo("0.2.1");
    assertThatThrownBy(() -> SemVer.requireSafeVersionToken("../evil"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> SemVer.requireSafeVersionToken("0.2.0/../../x"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> CliReleaseUpdater.requireSafeUrl("http://evil.example.com/app.jar"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(CliReleaseUpdater.requireSafeUrl("https://github.com/wychmod/qualityos-agent"))
        .startsWith("https://");
    assertThat(CliReleaseUpdater.requireSafeUrl("http://127.0.0.1:8080/test"))
        .startsWith("http://127.0.0.1");
  }

  @Test
  @DisplayName("TC-Q12-02：完整自更新下载、SHA-256 校验、指针切换与原子回滚")
  void fullUpgradeAndRollbackFlow(@TempDir Path tempDir) throws Exception {
    CliInstallHome home = new CliInstallHome(tempDir.resolve("cli-home"));
    home.ensureDirectories();
    Path initialJar = home.releaseJarPath("0.2.0");
    Files.writeString(initialJar, "old-jar-bytes", StandardCharsets.UTF_8);
    home.writeCurrentPointer("releases/qualityos-boot-0.2.0.jar");

    byte[] newJarBytes = "new-release-0.3.0-jar-content".getBytes(StandardCharsets.UTF_8);
    String expectedSha = sha256Hex(newJarBytes);

    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    int port = server.getAddress().getPort();
    String baseUrl = "http://127.0.0.1:" + port;

    String releaseJson =
        """
        {
          "tag_name": "v0.3.0",
          "html_url": "https://github.com/wychmod/qualityos-agent/releases/tag/v0.3.0",
          "draft": false,
          "assets": [
            {
              "name": "qualityos-boot-0.3.0.jar",
              "browser_download_url": "%s/download/qualityos-boot-0.3.0.jar"
            },
            {
              "name": "SHA256SUMS",
              "browser_download_url": "%s/download/SHA256SUMS"
            }
          ]
        }
        """
            .formatted(baseUrl, baseUrl);
    String sumsText = expectedSha + "  qualityos-boot-0.3.0.jar\n";

    server.createContext(
        "/repos/wychmod/qualityos-agent/releases/latest",
        ex -> respond(ex, 200, releaseJson.getBytes(StandardCharsets.UTF_8)));
    server.createContext("/download/qualityos-boot-0.3.0.jar", ex -> respond(ex, 200, newJarBytes));
    server.createContext(
        "/download/SHA256SUMS", ex -> respond(ex, 200, sumsText.getBytes(StandardCharsets.UTF_8)));
    server.start();
    try {
      CliReleaseUpdater updater = new CliReleaseUpdater(home, "wychmod/qualityos-agent", baseUrl);

      CliReleaseUpdater.UpgradeOutcome checked = updater.check("0.2.0", "stable", null);
      assertThat(checked.status()).isEqualTo("UPDATE_AVAILABLE");
      assertThat(checked.targetVersion()).isEqualTo("0.3.0");
      assertThat(home.readUpdateState()).isPresent();

      CliReleaseUpdater.UpgradeOutcome upgraded = updater.upgrade("0.2.0", "stable", null, false);
      assertThat(upgraded.status()).isEqualTo("UPGRADED");
      assertThat(upgraded.sha256()).isEqualTo(expectedSha);
      assertThat(home.readCurrentPointer()).contains("releases/qualityos-boot-0.3.0.jar");
      assertThat(Files.readAllBytes(home.releaseJarPath("0.3.0"))).isEqualTo(newJarBytes);

      CliReleaseUpdater.UpgradeOutcome rolledBack = updater.rollback("0.3.0");
      assertThat(rolledBack.status()).isEqualTo("ROLLED_BACK");
      assertThat(rolledBack.targetVersion()).isEqualTo("0.2.0");
      assertThat(home.readCurrentPointer()).contains("releases/qualityos-boot-0.2.0.jar");
    } finally {
      server.stop(0);
    }
  }

  @Test
  @DisplayName("TC-Q12-03：SHA-256 不一致时 Fail-Closed 拦截，不破坏现有指针")
  void corruptedChecksumFailsClosedAndKeepsCurrentPointer(@TempDir Path tempDir) throws Exception {
    CliInstallHome home = new CliInstallHome(tempDir.resolve("cli-home"));
    home.ensureDirectories();
    Files.writeString(home.releaseJarPath("0.2.0"), "good-jar", StandardCharsets.UTF_8);
    home.writeCurrentPointer("releases/qualityos-boot-0.2.0.jar");

    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    int port = server.getAddress().getPort();
    String baseUrl = "http://127.0.0.1:" + port;
    String releaseJson =
        """
        {
          "tag_name": "v0.3.1",
          "html_url": "https://github.com/wychmod/qualityos-agent/releases/tag/v0.3.1",
          "assets": [
            {
              "name": "qualityos-boot-0.3.1.jar",
              "browser_download_url": "%s/download/qualityos-boot-0.3.1.jar"
            },
            {
              "name": "SHA256SUMS",
              "browser_download_url": "%s/download/SHA256SUMS"
            }
          ]
        }
        """
            .formatted(baseUrl, baseUrl);
    String wrongSha = "0".repeat(64) + "  qualityos-boot-0.3.1.jar\n";

    server.createContext(
        "/repos/wychmod/qualityos-agent/releases/latest",
        ex -> respond(ex, 200, releaseJson.getBytes(StandardCharsets.UTF_8)));
    server.createContext(
        "/download/qualityos-boot-0.3.1.jar",
        ex -> respond(ex, 200, "tampered-bytes".getBytes(StandardCharsets.UTF_8)));
    server.createContext(
        "/download/SHA256SUMS", ex -> respond(ex, 200, wrongSha.getBytes(StandardCharsets.UTF_8)));
    server.start();
    try {
      CliReleaseUpdater updater = new CliReleaseUpdater(home, "wychmod/qualityos-agent", baseUrl);
      assertThatThrownBy(() -> updater.upgrade("0.2.0", "stable", null, false))
          .isInstanceOf(IOException.class)
          .hasMessageContaining("SHA-256");
      assertThat(home.readCurrentPointer()).contains("releases/qualityos-boot-0.2.0.jar");
      assertThat(Files.exists(home.releaseJarPath("0.3.1"))).isFalse();
    } finally {
      server.stop(0);
    }
  }

  private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status, byte[] body)
      throws IOException {
    exchange.sendResponseHeaders(status, body.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(body);
    }
  }

  private static String sha256Hex(byte[] bytes) throws Exception {
    MessageDigest md = MessageDigest.getInstance("SHA-256");
    return HexFormat.of().formatHex(md.digest(bytes));
  }
}
