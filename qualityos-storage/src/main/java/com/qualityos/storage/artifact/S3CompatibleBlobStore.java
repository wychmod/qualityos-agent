package com.qualityos.storage.artifact;

import com.qualityos.core.artifact.ArtifactBlobStore;
import com.qualityos.core.artifact.ArtifactStorageException;
import com.qualityos.core.artifact.TestEvidence;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * S3 兼容对象存储（PRD-Q05 / FR-006，research §R-04）。
 *
 * <p><b>零新增依赖</b>：AWS Signature Version 4 全部用 JDK 自带的 {@link MessageDigest} / {@link Mac} / {@link
 * HttpClient} 手写。理由不是「想炫技」，而是 AWS SDK v2 会拖进一整套 Netty / 序列化栈，把 fat JAR 撑大几十兆，并且每季度都要跟着补 CVE；
 * 本类只需要五个动词（PUT / GET / HEAD / DELETE / 预签名 GET），手写量在可控范围内。
 *
 * <p>SigV4 的关键口径（写错就签名不通过，且错误信息只有一句 {@code SignatureDoesNotMatch}）：
 *
 * <ol>
 *   <li><b>规范请求</b>：{@code METHOD \n CanonicalURI \n CanonicalQuery \n CanonicalHeaders \n
 *       SignedHeaders \n PayloadHash}；
 *   <li><b>CanonicalURI 必须逐段百分号编码两次之外只编一次</b>（本类用 {@code encodePath} 把 {@code /} 之外的字符全部编码， {@code
 *       /} 保留）；
 *   <li><b>CanonicalQuery 按名再按值字典序</b>；预签名里的 {@code X-Amz-Signature} 不参与签名；
 *   <li><b>签名密钥</b>是 {@code HMAC(HMAC(HMAC(HMAC("AWS4"+secret, date), region), "s3"),
 *       "aws4_request")}—— 四层，少一层就是密钥错误；
 *   <li><b>载荷哈希</b>：PUT 用正文的 SHA-256；GET / HEAD / DELETE 用空串的 SHA-256（{@code UNSIGNED-PAYLOAD}
 *       只在部分场景可用，本类一律用真实哈希，最保守）。
 * </ol>
 *
 * <p>凭证缺失时 <b>fail-fast</b>：构造期不崩（让装配能决定要不要启用 S3），但每次 {@link #put} / {@link #presign} 都抛 {@link
 * IllegalStateException}——绝不退化成匿名上传，那会让「以为存到 S3 了」变成静默丢证据。
 */
public final class S3CompatibleBlobStore implements ArtifactBlobStore {

  /** SigV4 算法标识。 */
  private static final String ALGORITHM = "AWS4-HMAC-SHA256";

  /** 服务名。 */
  private static final String SERVICE = "s3";

  /** 终止串。 */
  private static final String TERMINATOR = "aws4_request";

  private static final String EMPTY_PAYLOAD_SHA256 =
      "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

  private static final DateTimeFormatter AMZ_DATE =
      DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

  private static final DateTimeFormatter DATE_STAMP =
      DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);

  private static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(30);

  /** HTTP 2xx 下界（成功）。 */
  private static final int HTTP_OK_MIN = 200;

  /** HTTP 2xx 上界（不含）。 */
  private static final int HTTP_OK_MAX_EXCLUSIVE = 300;

  /** 对象不存在时的状态码。 */
  private static final int HTTP_NOT_FOUND = 404;

  private static final char[] HEX = "0123456789abcdef".toCharArray();

  /** query 分量的百分号编码要求大写十六进制（SigV4 UriEncode 明文规定）。 */
  private static final char[] UPPER_HEX = "0123456789ABCDEF".toCharArray();

  private final String endpoint;
  private final String region;
  private final String bucket;
  private final String accessKey;
  private final String secretKey;
  private final HttpClient httpClient;
  private final Clock clock;

  /**
   * @param endpoint S3 兼容端点（如 {@code https://minio.local:9000}）；非空时用作请求根
   * @param region 区域（{@code us-east-1} 等；MinIO 任意值均可，但必须与端点期望一致）
   * @param bucket 桶名
   * @param accessKey 访问键
   * @param secretKey 密钥
   * @param clock 时钟（预签名有效期基于它计算）
   */
  public S3CompatibleBlobStore(
      String endpoint,
      String region,
      String bucket,
      String accessKey,
      String secretKey,
      Clock clock) {
    this.endpoint = endpoint == null ? "" : endpoint.trim();
    this.region = (region == null || region.isBlank()) ? "us-east-1" : region.trim();
    this.bucket = bucket == null ? "" : bucket.trim();
    this.accessKey = accessKey == null ? "" : accessKey.trim();
    this.secretKey = secretKey == null ? "" : secretKey;
    this.clock = clock == null ? Clock.systemUTC() : clock;
    this.httpClient =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(5))
            .build();
  }

  @Override
  public String backend() {
    return TestEvidence.BACKEND_S3;
  }

  /** 五个必填项是否齐全。 */
  public boolean configured() {
    return !endpoint.isBlank() && !bucket.isBlank() && !accessKey.isBlank() && !secretKey.isBlank();
  }

  @Override
  public PutResult put(String key, byte[] content, String contentType) {
    requireConfigured();
    if (content == null) {
      throw new ArtifactStorageException("证据内容不能为空");
    }
    requireSafeKey(key);
    String payloadHash = sha256Hex(content);
    Instant now = clock.instant();
    SignedRequest signed =
        sign(
            "PUT",
            key,
            Map.of(),
            contentType == null ? "application/octet-stream" : contentType,
            payloadHash,
            now);
    HttpRequest request =
        signed.toBuilder()
            .timeout(DEFAULT_REQUEST_TIMEOUT)
            .PUT(HttpRequest.BodyPublishers.ofByteArray(content))
            .build();
    HttpResponse<Void> response = send(request, HttpResponse.BodyHandlers.discarding());
    requireSuccess(response.statusCode(), "PUT");
    return new PutResult(content.length, payloadHash);
  }

  @Override
  public InputStream get(String key) {
    requireConfigured();
    requireSafeKey(key);
    SignedRequest signed = sign("GET", key, Map.of(), null, EMPTY_PAYLOAD_SHA256, clock.instant());
    HttpRequest request = signed.toBuilder().timeout(DEFAULT_REQUEST_TIMEOUT).GET().build();
    HttpResponse<byte[]> response = send(request, HttpResponse.BodyHandlers.ofByteArray());
    requireSuccess(response.statusCode(), "GET");
    return new ByteArrayInputStream(response.body());
  }

  @Override
  public BlobMetadata head(String key) {
    requireConfigured();
    requireSafeKey(key);
    SignedRequest signed = sign("HEAD", key, Map.of(), null, EMPTY_PAYLOAD_SHA256, clock.instant());
    HttpRequest request =
        signed.toBuilder()
            .timeout(DEFAULT_REQUEST_TIMEOUT)
            .method("HEAD", HttpRequest.BodyPublishers.noBody())
            .build();
    HttpResponse<Void> response = send(request, HttpResponse.BodyHandlers.discarding());
    if (response.statusCode() == HTTP_NOT_FOUND) {
      return null;
    }
    requireSuccess(response.statusCode(), "HEAD");
    long length = response.headers().firstValueAsLong("content-length").orElse(0L);
    String contentType = response.headers().firstValue("content-type").orElse(null);
    return new BlobMetadata(length, contentType);
  }

  @Override
  public String presign(String key, Duration ttl) {
    requireConfigured();
    requireSafeKey(key);
    Duration effective =
        (ttl == null || ttl.isNegative() || ttl.isZero()) ? Duration.ofMinutes(15) : ttl;
    Instant now = clock.instant();
    String amzDate = AMZ_DATE.format(now);
    String dateStamp = DATE_STAMP.format(now);
    String scope = dateStamp + "/" + region + "/" + SERVICE + "/" + TERMINATOR;

    Map<String, String> query = new TreeMap<>();
    query.put("X-Amz-Algorithm", ALGORITHM);
    query.put("X-Amz-Credential", accessKey + "/" + scope);
    query.put("X-Amz-Date", amzDate);
    query.put("X-Amz-Expires", Long.toString(effective.toSeconds()));
    query.put("X-Amz-SignedHeaders", "host");

    String canonicalQuery = canonicalQuery(query);
    String canonicalRequest =
        String.join(
            "\n",
            "GET",
            canonicalUri(key),
            canonicalQuery,
            "host:" + host() + "\n",
            "host",
            "UNSIGNED-PAYLOAD");
    String signature = signature(scope, amzDate, canonicalRequest);
    return endpoint + requestPath(key) + "?" + canonicalQuery + "&X-Amz-Signature=" + signature;
  }

  @Override
  public boolean delete(String key) {
    requireConfigured();
    requireSafeKey(key);
    SignedRequest signed =
        sign("DELETE", key, Map.of(), null, EMPTY_PAYLOAD_SHA256, clock.instant());
    HttpRequest request =
        signed.toBuilder()
            .timeout(DEFAULT_REQUEST_TIMEOUT)
            .method("DELETE", HttpRequest.BodyPublishers.noBody())
            .build();
    HttpResponse<Void> response = send(request, HttpResponse.BodyHandlers.discarding());
    if (response.statusCode() == HTTP_NOT_FOUND) {
      return false;
    }
    requireSuccess(response.statusCode(), "DELETE");
    return true;
  }

  // ---------- SigV4 ----------

  private SignedRequest sign(
      String method,
      String key,
      Map<String, String> extraQuery,
      String contentType,
      String payloadHash,
      Instant now) {
    String amzDate = AMZ_DATE.format(now);
    String dateStamp = DATE_STAMP.format(now);
    Map<String, String> headers = new TreeMap<>();
    headers.put("host", host());
    headers.put("x-amz-content-sha256", payloadHash);
    headers.put("x-amz-date", amzDate);
    if (contentType != null && !contentType.isBlank()) {
      headers.put("content-type", contentType);
    }
    String signedHeaders = String.join(";", headers.keySet());
    String canonicalHeaders = canonicalHeaders(headers);
    String canonicalQuery = canonicalQuery(extraQuery);
    String canonicalRequest =
        String.join(
            "\n",
            method,
            canonicalUri(key),
            canonicalQuery,
            canonicalHeaders,
            signedHeaders,
            payloadHash);
    String scope = dateStamp + "/" + region + "/" + SERVICE + "/" + TERMINATOR;
    String signature = signature(scope, amzDate, canonicalRequest);
    String authorization =
        ALGORITHM
            + " Credential="
            + accessKey
            + "/"
            + scope
            + ", SignedHeaders="
            + signedHeaders
            + ", Signature="
            + signature;
    return new SignedRequest(
        endpoint + requestPath(key) + (canonicalQuery.isEmpty() ? "" : "?" + canonicalQuery),
        headers,
        authorization);
  }

  private String signature(String scope, String amzDate, String canonicalRequest) {
    String stringToSign =
        String.join(
            "\n",
            ALGORITHM,
            amzDate,
            scope,
            sha256Hex(canonicalRequest.getBytes(StandardCharsets.UTF_8)));
    byte[] dateKey =
        hmac(
            ("AWS4" + secretKey).getBytes(StandardCharsets.UTF_8),
            DATE_STAMP.format(clock.instant()));
    byte[] regionKey = hmac(dateKey, region);
    byte[] serviceKey = hmac(regionKey, SERVICE);
    byte[] signingKey = hmac(serviceKey, TERMINATOR);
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

  private String canonicalUri(String key) {
    String trimmed = key.startsWith("/") ? key.substring(1) : key;
    // 桶名是 DNS 风格的受控值（无需编码），对象键必须编码：签名与真实请求路径用的是同一串。
    return "/" + bucket + "/" + encodePath(trimmed);
  }

  /** 真实请求路径（已编码，与签名用的 canonical URI 同形）。 */
  private String requestPath(String key) {
    return canonicalUri(key);
  }

  /** 逐段百分号编码：{@code /} 保留，其余非 unreserved 字符全部编码（RFC 3986）。 */
  static String encodePath(String value) {
    StringBuilder encoded = new StringBuilder(value.length() + 16);
    for (byte raw : value.getBytes(StandardCharsets.UTF_8)) {
      int current = raw & 0xFF;
      char ch = (char) current;
      boolean unreserved =
          (ch >= 'A' && ch <= 'Z')
              || (ch >= 'a' && ch <= 'z')
              || (ch >= '0' && ch <= '9')
              || ch == '-'
              || ch == '_'
              || ch == '.'
              || ch == '~'
              || ch == '/';
      if (unreserved) {
        encoded.append(ch);
      } else {
        encoded.append('%');
        encoded.append(HEX[(current >> 4) & 0xF]);
        encoded.append(HEX[current & 0xF]);
      }
    }
    return encoded.toString();
  }

  /**
   * 查询串：按名再按值字典序，键值都做百分号编码。
   *
   * <p><b>query 分量必须用 {@link #encodeQueryComponent} 而不是 {@link #encodePath}</b>：SigV4 的 {@code
   * UriEncode} 规定「除 object key 之外，{@code /} 一律编码成 {@code %2F}」。{@code X-Amz-Credential} 的值是 {@code
   * <accessKey>/<date>/<region>/s3/aws4_request}，属于 query 值而不是 object key——保留裸斜杠会让服务端复算的 canonical
   * query 与客户端签名串不一致，真 S3 / MinIO 只回 {@code SignatureDoesNotMatch}（预签名下载链接永久 403）。
   */
  static String canonicalQuery(Map<String, String> query) {
    if (query == null || query.isEmpty()) {
      return "";
    }
    List<Map.Entry<String, String>> entries = new ArrayList<>(query.entrySet());
    entries.sort(
        Comparator.comparing(Map.Entry<String, String>::getKey).thenComparing(Map.Entry::getValue));
    StringBuilder built = new StringBuilder();
    for (Map.Entry<String, String> entry : entries) {
      if (built.length() > 0) {
        built.append('&');
      }
      built
          .append(encodeQueryComponent(entry.getKey()))
          .append('=')
          .append(encodeQueryComponent(entry.getValue()));
    }
    return built.toString();
  }

  /**
   * query 分量的 SigV4 {@code UriEncode}：与 {@link #encodePath} 的差别有两条——{@code /} 也要编码，十六进制用大写。
   *
   * <p>为什么不能复用 {@link #encodePath}：服务端（S3 / MinIO）会把收到的 query 解析成键值对再<b>重新编码</b>成 canonical
   * query，因此 {@code X-Amz-Credential} 里的 {@code <accessKey>/<date>/<region>/s3/aws4_request}
   * 在服务端一定是 {@code %2F} 形态。客户端若按裸斜杠签名，两边 canonical query 不同，只会回 {@code
   * SignatureDoesNotMatch}。规范同时要求 编码后的十六进制大写（{@code "%1A"}），空格用 {@code %20} 而不是 {@code +}。
   *
   * @param value 待编码的 query 名或值
   * @return 百分号编码后的串
   */
  static String encodeQueryComponent(String value) {
    String raw = value == null ? "" : value;
    StringBuilder encoded = new StringBuilder(raw.length() + 16);
    for (byte rawByte : raw.getBytes(StandardCharsets.UTF_8)) {
      int current = rawByte & 0xFF;
      char ch = (char) current;
      boolean unreserved =
          (ch >= 'A' && ch <= 'Z')
              || (ch >= 'a' && ch <= 'z')
              || (ch >= '0' && ch <= '9')
              || ch == '-'
              || ch == '_'
              || ch == '.'
              || ch == '~';
      if (unreserved) {
        encoded.append(ch);
      } else {
        encoded.append('%');
        encoded.append(UPPER_HEX[(current >> 4) & 0xF]);
        encoded.append(UPPER_HEX[current & 0xF]);
      }
    }
    return encoded.toString();
  }

  private static String canonicalHeaders(Map<String, String> headers) {
    StringBuilder built = new StringBuilder();
    for (Map.Entry<String, String> entry : headers.entrySet()) {
      built.append(entry.getKey()).append(':').append(entry.getValue().trim()).append('\n');
    }
    return built.toString();
  }

  private String host() {
    URI uri = URI.create(endpoint);
    String host = uri.getHost();
    int port = uri.getPort();
    return port < 0 ? host : host + ":" + port;
  }

  private <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
    try {
      return httpClient.send(request, handler);
    } catch (IOException failure) {
      throw new ArtifactStorageException("S3 请求失败", failure);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new ArtifactStorageException("S3 请求被中断", interrupted);
    }
  }

  private void requireConfigured() {
    if (!configured()) {
      throw new IllegalStateException(
          "qualityos.evidence.s3 的 endpoint / bucket / access-key / secret-key 未配置，拒绝访问对象存储");
    }
  }

  private static void requireSafeKey(String key) {
    if (key == null || key.isBlank()) {
      throw new ArtifactStorageException("证据对象键不能为空");
    }
    if (LocalManagedBlobStore.isUnsafeKey(key)) {
      throw new ArtifactStorageException("证据对象键非法");
    }
  }

  private static void requireSuccess(int status, String operation) {
    if (status >= HTTP_OK_MIN && status < HTTP_OK_MAX_EXCLUSIVE) {
      return;
    }
    throw new ArtifactStorageException("S3 " + operation + " 失败：HTTP " + status);
  }

  private static String hex(byte[] bytes) {
    StringBuilder hex = new StringBuilder(bytes.length * 2);
    for (byte value : bytes) {
      hex.append(HEX[(value >> 4) & 0xF]);
      hex.append(HEX[value & 0xF]);
    }
    return hex.toString();
  }

  /** 组装待发送请求（头由 {@link #sign} 产出，保证签名与实际发送的头逐字节一致）。 */
  private record SignedRequest(String uri, Map<String, String> headers, String authorization) {

    HttpRequest.Builder toBuilder() {
      HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(uri));
      Map<String, String> ordered = new LinkedHashMap<>(headers);
      for (Map.Entry<String, String> header : ordered.entrySet()) {
        if ("host".equals(header.getKey())) {
          // HttpClient 自己写 Host，显式设置会被拒（restricted header）。
          continue;
        }
        builder.header(header.getKey(), header.getValue());
      }
      builder.header("Authorization", authorization);
      return builder;
    }
  }

  @Override
  public String toString() {
    // 不回显 access-key / secret-key（诊断报告可能整体序列化 Bean）。
    return "S3CompatibleBlobStore[endpoint="
        + endpoint
        + ", bucket="
        + bucket
        + ", region="
        + region
        + ", credentials="
        + (configured() ? "<redacted>" : "<unset>")
        + "]";
  }

  /** 区域（测试断言用）。 */
  String region() {
    return region;
  }

  /** 与给定时刻对应的签名 {@code dateStamp}（{@code yyyyMMdd}，UTC；测试断言用）。 */
  String dateStampOf(Instant instant) {
    return DATE_STAMP.format(instant);
  }
}
