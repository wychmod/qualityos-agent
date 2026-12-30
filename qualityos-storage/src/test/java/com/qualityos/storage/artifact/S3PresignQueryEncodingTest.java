package com.qualityos.storage.artifact;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * PRD-Q05 / TC-Q05-06 回归：预签名 URL 的 canonical query 必须按 SigV4 的 {@code UriEncode} 编码。
 *
 * <p>SigV4 规定「除 object key 之外，{@code /} 一律编码成 {@code %2F}」。{@code X-Amz-Credential} 的值是 {@code
 * <accessKey>/<date>/<region>/s3/aws4_request}，属于 query 值而不是 object key，因此那三个斜杠必须是 {@code %2F}。真 S3
 * / MinIO 用服务端复算的 canonical query 比对签名，编错只会回 {@code SignatureDoesNotMatch}—— 预签名下载链接在真实对象存储上永远
 * 403，而本地 HttpServer 桩不验签，验不出来。
 */
class S3PresignQueryEncodingTest {

  private static final String BUCKET = "qos-evidence";
  private static final String ACCESS_KEY = "AKIAIOSFODNN7EXAMPLE";
  private static final String SECRET_KEY = "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY";
  private static final Instant NOW = Instant.parse("2026-12-29T10:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

  private static S3CompatibleBlobStore store() {
    return new S3CompatibleBlobStore(
        "https://minio.local:9000", "us-east-1", BUCKET, ACCESS_KEY, SECRET_KEY, CLOCK);
  }

  @Test
  @DisplayName("X-Amz-Credential 的 scope 分隔斜杠编码为 %2F（SigV4 UriEncode 口径）")
  void presignCredentialScopeSlashesArePercentEncoded() {
    String url = store().presign("default/fat/ev_1", Duration.ofMinutes(5));

    assertThat(url)
        .as("scope 分隔符必须是 %%2F；裸斜杠会让服务端复算的 canonical query 与客户端签名不一致")
        .contains("X-Amz-Credential=" + ACCESS_KEY + "%2F20261229%2Fus-east-1%2Fs3%2Faws4_request")
        .doesNotContain("X-Amz-Credential=" + ACCESS_KEY + "/20261229");
  }

  @Test
  @DisplayName("query 分量里不出现裸斜杠：object key 的 / 在 path，不在 query")
  void queryValuesHaveNoRawSlash() {
    String query =
        URI.create(store().presign("default/fat/ev_1", Duration.ofMinutes(5))).getRawQuery();
    assertThat(query).isNotNull();
    for (String pair : query.split("&")) {
      String value = pair.substring(pair.indexOf('=') + 1);
      assertThat(value).as("query 值不应含裸斜杠: %s", pair).doesNotContain("/");
    }
  }

  @Test
  @DisplayName("query 分量用与 SigV4 一致的编码：空格 %20、斜杠 %2F、加号 %2B")
  void queryEncodingFollowsUriEncode() {
    assertThat(S3CompatibleBlobStore.canonicalQuery(java.util.Map.of("k", "a b/c+d")))
        .isEqualTo("k=a%20b%2Fc%2Bd");
  }
}
