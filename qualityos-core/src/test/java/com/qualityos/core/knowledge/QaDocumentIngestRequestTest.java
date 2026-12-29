package com.qualityos.core.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** PRD-Q08：tags 规范化与非法元素必须返回 400 语义而不是 NPE。 */
class QaDocumentIngestRequestTest {

  @Test
  @DisplayName("tags 去重排序并去掉首尾空白")
  void normalizesTags() {
    QaDocumentIngestRequest request =
        new QaDocumentIngestRequest(
            " k.md ", QaDocType.PRD_MARKDOWN, " 2 ", List.of(" beta ", "alpha", "beta"), "body");
    assertThat(request.sourceKey()).isEqualTo("k.md");
    assertThat(request.version()).isEqualTo("2");
    assertThat(request.tags()).containsExactly("alpha", "beta");
  }

  @Test
  @DisplayName("tags 含 null 或空白元素返回 INVALID_REQUEST")
  void rejectsNullAndBlankTag() {
    assertThatThrownBy(
            () ->
                new QaDocumentIngestRequest(
                    "k.md", QaDocType.PRD_MARKDOWN, "1", Arrays.asList("ok", null), "body"))
        .isInstanceOfSatisfying(
            KnowledgeException.class,
            error -> assertThat(error.code()).isEqualTo(KnowledgeErrorCode.INVALID_REQUEST));
    assertThatThrownBy(
            () ->
                new QaDocumentIngestRequest(
                    "k.md", QaDocType.PRD_MARKDOWN, "1", List.of("  "), "body"))
        .isInstanceOfSatisfying(
            KnowledgeException.class,
            error -> assertThat(error.code()).isEqualTo(KnowledgeErrorCode.INVALID_REQUEST));
  }
}
