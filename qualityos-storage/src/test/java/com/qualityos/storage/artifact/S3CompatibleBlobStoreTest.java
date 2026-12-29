package com.qualityos.storage.artifact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.qualityos.core.artifact.ArtifactBlobStore;
import com.qualityos.core.artifact.ArtifactIds;
import com.qualityos.core.artifact.ArtifactStorageException;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * PRD-Q05 / TC-Q05-06：{@code S3CompatibleBlobStore} 的契约测试。
 *
 * <p>用一个本地 {@link HttpServer} 当 S3 端点（真 HTTP、真 SigV4 头），验证：
 *
 * <ul>
 *   <li>{@code put / get / head / delete} 的字节与 SHA-256 完全一致；
 *   <li>请求带齐 SigV4 必填头（{@code Authorization} 的四个要素、{@code x-amz-content-sha256}、{@code
 *       x-amz-date}）；
 *   <li>{@code presign} 产出带签名参数的查询串，且签名随 ttl 变化；
 *   <li>凭证缺失时 {@code put} / {@code presign} 立刻抛错（fail-fast），不发任何请求。
 * </ul>
 *
 * <p>除头齐全外，本类还用<b>测试侧独立实现</b>复算 SigV4 签名（PUT 的 Authorization 与 presign 的 X-Amz-Signature）， 确保
 * canonical query 的 {@code /} 编码为 {@code %2F}、签名密钥复用本次 scope 的 dateStamp，而不是只验证「看起来像签名」。
 */
class S3CompatibleBlobStoreTest {

  private static final String BUCKET = "qos-evidence";
  private static final String ACCESS_KEY = "AKIAIOSFODNN7EXAMPLE";
  private static final String SECRET_KEY = "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY";
  private static final Instant NOW = Instant.parse("2026-12-29T10:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

  private HttpServer server;
  private final Map<String, byte[]> objects = new ConcurrentHashMap<>();
  private final AtomicInteger requests = new AtomicInteger();
  private final AtomicInteger puts = new AtomicInteger();
  private final AtomicInteger deletes = new AtomicInteger();
  private volatile String lastAuthorization;
  private volatile String lastPayloadHash;
  private volatile String lastQuery;
  private volatile String lastMethod;
  private volatile String lastRawPath;
  private volatile String lastContentType;
  private volatile String lastAmzDate;
  private volatile String lastHost;

  @BeforeEach
  void startServer() throws IOException {
    objects.clear();
    requests.set(0);
    puts.set(0);
    deletes.set(0);
    lastAuthorization = null;
    lastPayloadHash = null;
    lastQuery = null;
    lastMethod = null;
    lastRawPath = null;
    lastContentType = null;
    lastAmzDate = null;
    lastHost = null;
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          requests.incrementAndGet();
          String path = exchange.getRequestURI().getPath();
          String key =
              path.startsWith("/" + BUCKET + "/") ? path.substring(BUCKET.length() + 2) : null;
          lastQuery = exchange.getRequestURI().getRawQuery();
          lastAuthorization = exchange.getRequestHeaders().getFirst("Authorization");
          lastPayloadHash = exchange.getRequestHeaders().getFirst("x-amz-content-sha256");
          lastMethod = exchange.getRequestMethod();
          lastRawPath = exchange.getRequestURI().getRawPath();
          lastContentType = exchange.getRequestHeaders().getFirst("content-type");
          lastAmzDate = exchange.getRequestHeaders().getFirst("x-amz-date");
          lastHost = exchange.getRequestHeaders().getFirst("host");
          String method = exchange.getRequestMethod();
          try {
            switch (method) {
              case "PUT" -> {
                objects.put(key, exchange.getRequestBody().readAllBytes());
                puts.incrementAndGet();
                exchange.sendResponseHeaders(200, -1);
              }
              case "GET" -> {
                byte[] body = objects.get(key);
                if (body == null) {
                  exchange.sendResponseHeaders(404, -1);
                } else {
                  exchange.sendResponseHeaders(200, body.length);
                  exchange.getResponseBody().write(body);
                }
              }
              case "HEAD" -> {
                byte[] body = objects.get(key);
                if (body == null) {
                  exchange.sendResponseHeaders(404, -1);
                } else {
                  exchange.getResponseHeaders().add("Content-Type", "image/png");
                  // HEAD 不能带正数长度：HttpServer 会按「固定长度」等正文，直到超时。
                  exchange.getResponseHeaders().add("Content-Length", Long.toString(body.length));
                  exchange.sendResponseHeaders(200, -1);
                }
              }
              case "DELETE" -> {
                boolean existed = objects.remove(key) != null;
                deletes.incrementAndGet();
                exchange.sendResponseHeaders(existed ? 204 : 404, -1);
              }
              default -> exchange.sendResponseHeaders(405, -1);
            }
          } finally {
            exchange.close();
          }
        });
    server.start();
  }

  @AfterEach
  void stopServer() {
    server.stop(0);
  }

  private S3CompatibleBlobStore store() {
    return new S3CompatibleBlobStore(
        "http://127.0.0.1:" + server.getAddress().getPort(),
        "us-east-1",
        BUCKET,
        ACCESS_KEY,
        SECRET_KEY,
        CLOCK);
  }

  private S3CompatibleBlobStore unconfiguredStore() {
    return new S3CompatibleBlobStore("", "us-east-1", "", "", "", CLOCK);
  }

  @Test
  @DisplayName("put / get / head / delete 往返：字节与 SHA-256 与写前逐字节一致")
  void roundTripPreservesBytesAndSha256() throws IOException {
    S3CompatibleBlobStore store = store();
    byte[] screenshot = "PNG-BYTES-8f3a".getBytes(StandardCharsets.US_ASCII);

    ArtifactBlobStore.PutResult put = store.put("default/fat/ev_1", screenshot, "image/png");
    assertThat(put.sizeBytes()).isEqualTo(screenshot.length);
    assertThat(put.sha256()).isEqualTo(ArtifactIds.sha256Hex(screenshot));
    assertThat(puts.get()).isEqualTo(1);

    try (InputStream input = store.get("default/fat/ev_1")) {
      assertThat(input.readAllBytes()).isEqualTo(screenshot);
    }

    ArtifactBlobStore.BlobMetadata head = store.head("default/fat/ev_1");
    assertThat(head).isNotNull();
    assertThat(head.sizeBytes()).isEqualTo(screenshot.length);

    assertThat(store.head("default/fat/absent")).isNull();
    assertThat(store.delete("default/fat/ev_1")).isTrue();
    assertThat(store.delete("default/fat/ev_1")).isFalse();
    assertThat(deletes.get()).isEqualTo(2);
  }

  @Test
  @DisplayName("SigV4 头齐全：Authorization 四要素 + 载荷哈希 + 日期 + 签名")
  void requestsCarrySigV4Headers() {
    store().put("default/local/ev_2", "abc".getBytes(StandardCharsets.UTF_8), "text/plain");

    assertThat(lastAuthorization).startsWith("AWS4-HMAC-SHA256 Credential=");
    assertThat(lastAuthorization)
        .contains("Credential=" + ACCESS_KEY + "/20261229/us-east-1/s3/aws4_request");
    assertThat(lastAuthorization).contains("SignedHeaders=").contains("Signature=");
    // PUT 的载荷哈希必须是正文的 SHA-256（不是 UNSIGNED-PAYLOAD）。
    assertThat(lastPayloadHash)
        .isEqualTo(ArtifactIds.sha256Hex("abc".getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  @DisplayName("presign：返回带 X-Amz-* 参数的签名 URL，ttl 与签名一起变化，且不发请求")
  void presignProducesSignedQueryWithoutRequest() {
    S3CompatibleBlobStore store = store();
    int before = requests.get();

    String shortUrl = store.presign("default/fat/ev_1", Duration.ofMinutes(5));
    String longUrl = store.presign("default/fat/ev_1", Duration.ofMinutes(60));

    assertThat(shortUrl)
        .startsWith("http://127.0.0.1:")
        .contains("/" + BUCKET + "/default/fat/ev_1?")
        .contains("X-Amz-Algorithm=AWS4-HMAC-SHA256")
        .contains("X-Amz-Credential=")
        .contains("X-Amz-Date=20261229T100000Z")
        .contains("X-Amz-SignedHeaders=host")
        .contains("X-Amz-Signature=");
    assertThat(shortUrl).contains("X-Amz-Expires=300");
    assertThat(longUrl).contains("X-Amz-Expires=3600");
    assertThat(shortUrl).isNotEqualTo(longUrl);
    // 生成链接是纯本地计算：不该触碰网络。
    assertThat(requests.get()).isEqualTo(before);
  }

  @Test
  @DisplayName("无凭证 fail-fast：构造不崩，但 put / presign 立刻抛错且零请求")
  void missingCredentialsFailFast() {
    S3CompatibleBlobStore store = unconfiguredStore();
    assertThat(store.configured()).isFalse();

    assertThatThrownBy(() -> store.put("k", "v".getBytes(StandardCharsets.UTF_8), "text/plain"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("qualityos.evidence.s3");
    assertThatThrownBy(() -> store.presign("k", Duration.ofMinutes(5)))
        .isInstanceOf(IllegalStateException.class);
    assertThat(requests.get()).isZero();
  }

  @Test
  @DisplayName("对象键越界：前置斜杠 / .. 段 / 连续分隔符一律拒绝，且不发请求")
  void unsafeKeysAreRejectedBeforeAnyRequest() {
    S3CompatibleBlobStore store = store();
    for (String key : new String[] {"/abs", "a/../b", "a//b"}) {
      assertThatThrownBy(() -> store.put(key, new byte[] {1}, "text/plain"))
          .as(key)
          .isInstanceOf(ArtifactStorageException.class);
    }
    assertThat(requests.get()).isZero();
  }

  @Test
  @DisplayName("toString 不回显凭证")
  void toStringRedactsCredentials() {
    assertThat(store().toString()).contains("<redacted>").doesNotContain(SECRET_KEY);
    assertThat(unconfiguredStore().toString()).contains("<unset>");
  }

  @Test
  @DisplayName("路径编码：非 unreserved 字符百分号编码，斜杠保留")
  void pathEncodingKeepsSlashesAndEncodesOthers() {
    assertThat(S3CompatibleBlobStore.encodePath("a b/c+d")).isEqualTo("a%20b/c%2Bd");
    assertThat(S3CompatibleBlobStore.encodePath("项目/文件")).startsWith("%E9%A1%B9%E7%9B%AE/");
    assertThat(S3CompatibleBlobStore.encodeQueryComponent("a/b c")).isEqualTo("a%2Fb%20c");
  }

  @Test
  @DisplayName("PUT 签名可独立复算：canonical 路径/头/载荷哈希与 dateStamp 全部一致")
  void putAuthorizationMatchesIndependentSigV4Recomputation() {
    store()
        .put("default/fat/ev space+1", "sigv4-body".getBytes(StandardCharsets.UTF_8), "text/plain");

    assertThat(lastAuthorization).contains("Signature=");
    String expected =
        expectedSignature(
            lastMethod,
            lastRawPath,
            lastQuery == null ? "" : lastQuery,
            "content-type:"
                + lastContentType
                + "\n"
                + "host:"
                + lastHost
                + "\n"
                + "x-amz-content-sha256:"
                + lastPayloadHash
                + "\n"
                + "x-amz-date:"
                + lastAmzDate
                + "\n",
            "content-type;host;x-amz-content-sha256;x-amz-date",
            lastPayloadHash,
            lastAmzDate,
            "us-east-1");
    assertThat(lastAuthorization).endsWith("Signature=" + expected);
  }

  @Test
  @DisplayName("presign 签名可独立复算：X-Amz-Credential 中的 / 必须编码为 %2F")
  void presignEncodesSlashInCredentialAndMatchesRecomputation() {
    S3CompatibleBlobStore store = store();
    String url = store.presign("default/fat/ev 1", Duration.ofMinutes(5));

    String expectedCredential = ACCESS_KEY + "%2F20261229%2Fus-east-1%2Fs3%2Faws4_request";
    assertThat(url).contains("X-Amz-Credential=" + expectedCredential);
    assertThat(url).doesNotContain("X-Amz-Credential=" + ACCESS_KEY + "/20261229");

    URI uri = URI.create(url);
    String rawQuery = uri.getRawQuery();
    int signatureIndex = rawQuery.indexOf("&X-Amz-Signature=");
    assertThat(signatureIndex).isPositive();
    String canonicalQuery = rawQuery.substring(0, signatureIndex);
    String actualSignature = rawQuery.substring(signatureIndex + "&X-Amz-Signature=".length());

    String expected =
        expectedSignature(
            "GET",
            uri.getRawPath(),
            canonicalQuery,
            "host:127.0.0.1:" + server.getAddress().getPort() + "\n",
            "host",
            "UNSIGNED-PAYLOAD",
            "20261229T100000Z",
            "us-east-1");
    assertThat(actualSignature).isEqualTo(expected);
  }

  @Test
  @DisplayName("签名密钥复用 scope 的 dateStamp：时钟跨零点时仍按同一日期派生密钥")
  void signatureReusesScopeDateStampWhenClockTicks() {
    Instant beforeMidnight = Instant.parse("2026-12-29T23:59:59Z");
    Instant afterMidnight = Instant.parse("2026-12-30T00:00:01Z");
    Clock ticking = new TickingClock(beforeMidnight, afterMidnight);
    S3CompatibleBlobStore store =
        new S3CompatibleBlobStore(
            "http://127.0.0.1:" + server.getAddress().getPort(),
            "us-east-1",
            BUCKET,
            ACCESS_KEY,
            SECRET_KEY,
            ticking);

    store.put("default/fat/ev-midnight", "midnight".getBytes(StandardCharsets.UTF_8), "text/plain");

    assertThat(lastAuthorization)
        .contains("Credential=" + ACCESS_KEY + "/20261229/us-east-1/s3/aws4_request");
    String expected =
        expectedSignature(
            lastMethod,
            lastRawPath,
            "",
            "content-type:"
                + lastContentType
                + "\n"
                + "host:"
                + lastHost
                + "\n"
                + "x-amz-content-sha256:"
                + lastPayloadHash
                + "\n"
                + "x-amz-date:"
                + lastAmzDate
                + "\n",
            "content-type;host;x-amz-content-sha256;x-amz-date",
            lastPayloadHash,
            lastAmzDate,
            "us-east-1");
    assertThat(lastAuthorization).endsWith("Signature=" + expected);
  }

  /** 测试侧独立实现的 SigV4 签名：不复用生产类的任何签名代码。 */
  private static String expectedSignature(
      String method,
      String canonicalUri,
      String canonicalQuery,
      String canonicalHeaders,
      String signedHeaders,
      String payloadHash,
      String amzDate,
      String region) {
    String dateStamp = amzDate.substring(0, 8);
    String scope = dateStamp + "/" + region + "/s3/aws4_request";
    String canonicalRequest =
        String.join(
            "\n",
            method,
            canonicalUri,
            canonicalQuery,
            canonicalHeaders,
            signedHeaders,
            payloadHash);
    String stringToSign =
        String.join(
            "\n",
            "AWS4-HMAC-SHA256",
            amzDate,
            scope,
            sha256Hex(canonicalRequest.getBytes(StandardCharsets.UTF_8)));
    byte[] dateKey = hmac(("AWS4" + SECRET_KEY).getBytes(StandardCharsets.UTF_8), dateStamp);
    byte[] regionKey = hmac(dateKey, region);
    byte[] serviceKey = hmac(regionKey, "s3");
    byte[] signingKey = hmac(serviceKey, "aws4_request");
    return hex(hmac(signingKey, stringToSign));
  }

  private static byte[] hmac(byte[] key, String value) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(key, "HmacSHA256"));
      return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException | InvalidKeyException failure) {
      throw new IllegalStateException("HmacSHA256 不可用", failure);
    }
  }

  private static String sha256Hex(byte[] content) {
    try {
      return hex(MessageDigest.getInstance("SHA-256").digest(content));
    } catch (NoSuchAlgorithmException failure) {
      throw new IllegalStateException("SHA-256 不可用", failure);
    }
  }

  private static String hex(byte[] bytes) {
    StringBuilder builder = new StringBuilder(bytes.length * 2);
    for (byte value : bytes) {
      builder.append(Character.forDigit((value >> 4) & 0xF, 16));
      builder.append(Character.forDigit(value & 0xF, 16));
    }
    return builder.toString();
  }

  /** 每次读取都推进的时钟：专门暴露「签名时又读一次 clock」的缺陷。 */
  private static final class TickingClock extends Clock {

    private final Instant first;
    private final Instant second;
    private final AtomicInteger calls = new AtomicInteger();

    private TickingClock(Instant first, Instant second) {
      this.first = first;
      this.second = second;
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return calls.getAndIncrement() == 0 ? first : second;
    }
  }
}
