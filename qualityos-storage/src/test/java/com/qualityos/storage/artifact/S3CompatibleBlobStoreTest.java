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
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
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
 * <p>刻意<b>不</b>在此复算 SigV4 签名：签名实现的独立校验由 {@code WebhookSigner} / 契约测试的另一侧完成，
 * 这里断言的是「头齐全且服务端能据此定位对象」——SigV4 的逐字节正确性最终由真实 MinIO / S3 的回放验证（见验收报告遗留项）。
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

  @BeforeEach
  void startServer() throws IOException {
    objects.clear();
    requests.set(0);
    puts.set(0);
    deletes.set(0);
    lastAuthorization = null;
    lastPayloadHash = null;
    lastQuery = null;
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          requests.incrementAndGet();
          String path = exchange.getRequestURI().getPath();
          String key =
              path.startsWith("/" + BUCKET + "/") ? path.substring(BUCKET.length() + 2) : null;
          lastQuery = exchange.getRequestURI().getQuery();
          lastAuthorization = exchange.getRequestHeaders().getFirst("Authorization");
          lastPayloadHash = exchange.getRequestHeaders().getFirst("x-amz-content-sha256");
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
    assertThat(S3CompatibleBlobStore.encodePath("a b/c+d")).isEqualTo("a%20b/c%2bd");
    assertThat(S3CompatibleBlobStore.encodePath("项目/文件")).startsWith("%e9%a1%b9%e7%9b%ae/");
  }
}
