package com.qualityos.cli.update;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * QualityOS CLI 自更新执行器（基于 GitHub Releases + SHA-256 强校验 + 无锁指针切换）。
 *
 * <p>安全底线（Fail-Closed）：
 *
 * <ul>
 *   <li>远端 API 与下载链接强制 {@code https://}（仅对显式回环地址 {@code localhost}/{@code 127.0.0.1} 放行 {@code
 *       http://} 用于本地单测或镜像调试）；
 *   <li>下载完成后必须通过同 Release 的 {@code SHA256SUMS} 校验，任何缺失或不一致均立即拒绝安装并删除临时文件；
 *   <li>先落不可变文件 {@code lib/releases/qualityos-boot-<ver>.jar}，校验通过后再原子切换 {@code lib/current.txt}。
 * </ul>
 */
public final class CliReleaseUpdater {

  public static final String DEFAULT_REPO = "wychmod/qualityos-agent";
  public static final String DEFAULT_API_BASE = "https://api.github.com";
  public static final String CHANNEL_STABLE = "stable";
  public static final String CHANNEL_NIGHTLY = "nightly";

  private static final Pattern SAFE_REPO = Pattern.compile("^[a-zA-Z0-9._-]+/[a-zA-Z0-9._-]+$");
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(15);
  private static final Duration METADATA_TIMEOUT = Duration.ofSeconds(20);
  private static final Duration DOWNLOAD_TIMEOUT = Duration.ofMinutes(3);
  private static final String SCHEME_HTTPS = "https";
  private static final String SCHEME_HTTP = "http";
  private static final int HTTP_OK_MIN = 200;
  private static final int HTTP_REDIRECT_MIN = 300;

  private final HttpClient httpClient;
  private final String apiBase;
  private final String repo;
  private final CliInstallHome installHome;

  public CliReleaseUpdater(CliInstallHome installHome, String repo, String apiBase) {
    this.installHome = new CliInstallHome(installHome.root());
    this.repo = validateRepo(repo);
    this.apiBase = trimTrailingSlash(requireSafeUrl(apiBase));
    this.httpClient =
        HttpClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
  }

  /** 查询目标通道（或指定版本）的最新 Release 元数据并写入非阻塞状态缓存。 */
  public ReleaseMetadata fetchLatest(String channel, String requestedVersion)
      throws IOException, InterruptedException {
    String normalizedChannel = normalizeChannel(channel);
    String url;
    if (requestedVersion != null && !requestedVersion.isBlank()) {
      String safe = SemVer.requireSafeVersionToken(requestedVersion);
      String tag = safe.startsWith("v") ? safe : "v" + safe;
      url = apiBase + "/repos/" + repo + "/releases/tags/" + tag;
    } else if (CHANNEL_NIGHTLY.equals(normalizedChannel)) {
      url = apiBase + "/repos/" + repo + "/releases?per_page=10";
    } else {
      url = apiBase + "/repos/" + repo + "/releases/latest";
    }

    JsonNode body = getJson(url);
    JsonNode releaseNode = selectReleaseNode(body, normalizedChannel, requestedVersion);
    ReleaseMetadata metadata = parseReleaseNode(releaseNode, normalizedChannel);
    try {
      installHome.writeUpdateState(
          new CliInstallHome.UpdateState(
              metadata.version(),
              normalizedChannel,
              repo,
              metadata.htmlUrl(),
              Instant.now().toString()));
    } catch (IOException ignored) {
      // 缓存写入失败不影响主流程。
    }
    return metadata;
  }

  /** 检查是否有可用更新，不修改本地安装文件。 */
  public UpgradeOutcome check(String currentVersion, String channel, String requestedVersion)
      throws IOException, InterruptedException {
    ReleaseMetadata latest = fetchLatest(channel, requestedVersion);
    boolean updateAvailable =
        (requestedVersion != null && !requestedVersion.isBlank())
            ? !SemVer.requireSafeVersionToken(requestedVersion).equals(stripV(currentVersion))
            : SemVer.isNewer(latest.version(), currentVersion);
    return new UpgradeOutcome(
        updateAvailable ? "UPDATE_AVAILABLE" : "UP_TO_DATE",
        stripV(currentVersion),
        latest.version(),
        latest.channel(),
        latest.htmlUrl(),
        null,
        null,
        updateAvailable ? "发现新版本 " + latest.version() : "当前已是最新版本");
  }

  /** 执行完整安全自更新：拉取元数据 → 下载 JAR 与 SHA256SUMS → 强校验 → 原子切换指针。 */
  public UpgradeOutcome upgrade(
      String currentVersion, String channel, String requestedVersion, boolean force)
      throws IOException, InterruptedException {
    ReleaseMetadata latest = fetchLatest(channel, requestedVersion);
    boolean shouldInstall =
        force
            || (requestedVersion != null && !requestedVersion.isBlank())
            || SemVer.isNewer(latest.version(), currentVersion);
    if (!shouldInstall) {
      return new UpgradeOutcome(
          "UP_TO_DATE",
          stripV(currentVersion),
          latest.version(),
          latest.channel(),
          latest.htmlUrl(),
          installHome.readCurrentPointer().orElse(null),
          null,
          "当前版本 " + stripV(currentVersion) + " 已是最新（可使用 --force 强制重装）");
    }

    if (latest.jarDownloadUrl() == null || latest.jarAssetName() == null) {
      throw new IOException("Release " + latest.tagName() + " 未包含可执行 qualityos-boot-*.jar 资产");
    }
    if (latest.checksumsDownloadUrl() == null) {
      throw new IOException("Release " + latest.tagName() + " 缺少 SHA256SUMS 校验文件，已按安全策略中止升级");
    }

    String checksumText = getText(latest.checksumsDownloadUrl());
    String expectedSha =
        parseExpectedSha256(checksumText, latest.jarAssetName())
            .orElseThrow(
                () ->
                    new IOException("SHA256SUMS 中未找到资产 " + latest.jarAssetName() + " 的校验和，已中止升级"));

    installHome.ensureDirectories();
    Path targetJar = installHome.releaseJarPath(latest.version());
    Path tempJar = Files.createTempFile(installHome.releasesDir(), "download-", ".tmp");
    try {
      downloadToFile(latest.jarDownloadUrl(), tempJar);
      String actualSha = computeSha256(tempJar);
      if (!SemVer.asciiLower(expectedSha).equals(SemVer.asciiLower(actualSha))) {
        throw new IOException("SHA-256 校验失败（期望 " + expectedSha + "，实际 " + actualSha + "），已丢弃损坏文件");
      }
      CliInstallHome.moveReplacing(tempJar, targetJar);
    } finally {
      Files.deleteIfExists(tempJar);
    }

    String previousPointer = installHome.readCurrentPointer().orElse(null);
    String nextPointer = "releases/" + fileNameOf(targetJar);
    installHome.writeCurrentPointer(nextPointer);
    installHome.writeManifest(
        new CliInstallHome.InstallManifest(
            latest.version(),
            latest.channel(),
            repo,
            nextPointer,
            previousPointer,
            expectedSha,
            Instant.now().toString()));
    installHome.pruneOldReleases(targetJar, CliInstallHome.MAX_RETAINED_RELEASES);

    return new UpgradeOutcome(
        "UPGRADED",
        stripV(currentVersion),
        latest.version(),
        latest.channel(),
        latest.htmlUrl(),
        nextPointer,
        expectedSha,
        "已成功升级至 " + latest.version() + "（SHA-256 校验通过，下次执行 qos-agent 即生效）");
  }

  /** 原子回滚到上一个缓存发行版。 */
  public UpgradeOutcome rollback(String currentVersion) throws IOException {
    Optional<Path> previousOpt = installHome.findPreviousReleaseJar();
    if (previousOpt.isEmpty()) {
      throw new IOException("未找到可回滚的历史版本（" + installHome.releasesDir() + " 中没有旧发行包）");
    }
    Path previousJar = previousOpt.get();
    String currentPointer = installHome.readCurrentPointer().orElse(null);
    String prevFileName = fileNameOf(previousJar);
    String nextPointer = "releases/" + prevFileName;
    String targetVersion = extractVersionFromJarName(prevFileName);
    String sha = computeSha256(previousJar);

    installHome.writeCurrentPointer(nextPointer);
    installHome.writeManifest(
        new CliInstallHome.InstallManifest(
            targetVersion,
            installHome
                .readManifest()
                .map(CliInstallHome.InstallManifest::channel)
                .orElse(CHANNEL_STABLE),
            repo,
            nextPointer,
            currentPointer,
            sha,
            Instant.now().toString()));

    return new UpgradeOutcome(
        "ROLLED_BACK",
        stripV(currentVersion),
        targetVersion,
        installHome
            .readManifest()
            .map(CliInstallHome.InstallManifest::channel)
            .orElse(CHANNEL_STABLE),
        "",
        nextPointer,
        sha,
        "已原子回滚至 " + targetVersion + "（下次执行 qos-agent 即生效）");
  }

  /** 从 {@code SHA256SUMS} 文本中提取指定文件名的 64 位十六进制 SHA-256。 */
  public static Optional<String> parseExpectedSha256(String sumsText, String assetName) {
    if (sumsText == null || assetName == null || assetName.isBlank()) {
      return Optional.empty();
    }
    String[] lines = sumsText.split("\\r?\\n");
    for (String line : lines) {
      String trimmed = line.trim();
      if (trimmed.isEmpty() || trimmed.startsWith("#")) {
        continue;
      }
      String[] parts = trimmed.split("\\s+");
      if (parts.length < 2) {
        continue;
      }
      String hash = parts[0].trim();
      String file = parts[parts.length - 1].trim();
      if (file.startsWith("*")) {
        file = file.substring(1);
      }
      if (assetName.equals(file) && hash.length() == 64 && hash.matches("^[0-9a-fA-F]{64}$")) {
        return Optional.of(SemVer.asciiLower(hash));
      }
    }
    return Optional.empty();
  }

  /** 计算文件 SHA-256 十六进制小写摘要。 */
  public static String computeSha256(Path file) throws IOException {
    MessageDigest digest;
    try {
      digest = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("JDK 缺少 SHA-256 算法", e);
    }
    byte[] buffer = new byte[16_384];
    try (InputStream in = Files.newInputStream(file)) {
      int read;
      while ((read = in.read(buffer)) != -1) {
        digest.update(buffer, 0, read);
      }
    }
    return HexFormat.of().formatHex(digest.digest());
  }

  /** 校验 URL 必须为 https://（回环测试地址 localhost / 127.0.0.1 允许 http://）。 */
  public static String requireSafeUrl(String rawUrl) {
    if (rawUrl == null || rawUrl.isBlank()) {
      throw new IllegalArgumentException("URL 不能为空");
    }
    URI uri = URI.create(rawUrl.trim());
    String scheme = uri.getScheme() == null ? "" : SemVer.asciiLower(uri.getScheme());
    String host = uri.getHost() == null ? "" : SemVer.asciiLower(uri.getHost());
    if (SCHEME_HTTPS.equals(scheme)) {
      return uri.toString();
    }
    boolean isLoopback = "127.0.0.1".equals(host) || "localhost".equals(host);
    if (SCHEME_HTTP.equals(scheme) && isLoopback) {
      return uri.toString();
    }
    throw new IllegalArgumentException("安全策略拒绝非 HTTPS 更新地址: " + rawUrl);
  }

  public static String validateRepo(String rawRepo) {
    String value = (rawRepo == null || rawRepo.isBlank()) ? DEFAULT_REPO : rawRepo.trim();
    if (!SAFE_REPO.matcher(value).matches()) {
      throw new IllegalArgumentException("非法 GitHub 仓库格式（期望 owner/repo）: " + value);
    }
    return value;
  }

  public static String normalizeChannel(String rawChannel) {
    if (rawChannel == null || rawChannel.isBlank()) {
      return CHANNEL_STABLE;
    }
    String lower = SemVer.asciiLower(rawChannel.trim());
    if (!CHANNEL_STABLE.equals(lower) && !CHANNEL_NIGHTLY.equals(lower)) {
      throw new IllegalArgumentException("不支持的更新通道（可选 stable / nightly）: " + rawChannel);
    }
    return lower;
  }

  private JsonNode getJson(String url) throws IOException, InterruptedException {
    String safeUrl = requireSafeUrl(url);
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(safeUrl))
            .timeout(METADATA_TIMEOUT)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "qualityos-cli")
            .GET()
            .build();
    HttpResponse<String> response =
        httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    if (response.statusCode() < HTTP_OK_MIN || response.statusCode() >= HTTP_REDIRECT_MIN) {
      throw new IOException("获取 Release 元数据失败（HTTP " + response.statusCode() + "）: " + safeUrl);
    }
    return JSON.readTree(response.body());
  }

  private String getText(String url) throws IOException, InterruptedException {
    String safeUrl = requireSafeUrl(url);
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(safeUrl))
            .timeout(METADATA_TIMEOUT)
            .header("User-Agent", "qualityos-cli")
            .GET()
            .build();
    HttpResponse<String> response =
        httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    if (response.statusCode() < HTTP_OK_MIN || response.statusCode() >= HTTP_REDIRECT_MIN) {
      throw new IOException("下载校验文件失败（HTTP " + response.statusCode() + "）");
    }
    return response.body();
  }

  private void downloadToFile(String url, Path target) throws IOException, InterruptedException {
    String safeUrl = requireSafeUrl(url);
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(safeUrl))
            .timeout(DOWNLOAD_TIMEOUT)
            .header("User-Agent", "qualityos-cli")
            .GET()
            .build();
    HttpResponse<Path> response =
        httpClient.send(request, HttpResponse.BodyHandlers.ofFile(target));
    if (response.statusCode() < HTTP_OK_MIN || response.statusCode() >= HTTP_REDIRECT_MIN) {
      throw new IOException("下载发行包失败（HTTP " + response.statusCode() + "）");
    }
  }

  private static JsonNode selectReleaseNode(JsonNode root, String channel, String requestedVersion)
      throws IOException {
    if (requestedVersion != null && !requestedVersion.isBlank()) {
      return root;
    }
    if (CHANNEL_NIGHTLY.equals(channel) && root.isArray()) {
      for (JsonNode item : root) {
        if (!item.path("draft").asBoolean(false)) {
          return item;
        }
      }
      throw new IOException("未在 nightly 通道找到可用的 Release");
    }
    return root;
  }

  private static ReleaseMetadata parseReleaseNode(JsonNode node, String channel)
      throws IOException {
    String tagName = node.path("tag_name").asText("").trim();
    if (tagName.isEmpty()) {
      throw new IOException("Release 响应缺少 tag_name 字段");
    }
    String version = SemVer.requireSafeVersionToken(tagName);
    String htmlUrl = node.path("html_url").asText("");
    String jarName = null;
    String jarUrl = null;
    String sumsUrl = null;
    JsonNode assets = node.path("assets");
    if (assets.isArray()) {
      for (JsonNode asset : assets) {
        String name = asset.path("name").asText("");
        String download = asset.path("browser_download_url").asText("");
        if (name.startsWith("qualityos-boot-") && name.endsWith(".jar")) {
          jarName = name;
          jarUrl = download;
        } else if ("SHA256SUMS".equals(name)) {
          sumsUrl = download;
        }
      }
    }
    return new ReleaseMetadata(tagName, version, channel, htmlUrl, jarName, jarUrl, sumsUrl);
  }

  private static String stripV(String raw) {
    if (raw == null || raw.isBlank()) {
      return "dev";
    }
    String trimmed = raw.trim();
    return (trimmed.startsWith("v") || trimmed.startsWith("V")) ? trimmed.substring(1) : trimmed;
  }

  private static String trimTrailingSlash(String url) {
    return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
  }

  private static String fileNameOf(Path path) {
    return Objects.requireNonNull(path.getFileName(), "path fileName must not be null").toString();
  }

  private static String extractVersionFromJarName(String filename) {
    String prefix = "qualityos-boot-";
    String suffix = ".jar";
    if (filename.startsWith(prefix) && filename.endsWith(suffix)) {
      return filename.substring(prefix.length(), filename.length() - suffix.length());
    }
    return filename;
  }

  /** GitHub Release 关键元数据。 */
  public record ReleaseMetadata(
      String tagName,
      String version,
      String channel,
      String htmlUrl,
      String jarAssetName,
      String jarDownloadUrl,
      String checksumsDownloadUrl) {}

  /** 升级/检查/回滚结果载荷（支持文本与 JSON 双格式输出）。 */
  public record UpgradeOutcome(
      String status,
      String currentVersion,
      String targetVersion,
      String channel,
      String releaseUrl,
      String activeJar,
      String sha256,
      String message) {}
}
