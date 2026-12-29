package com.qualityos.knowledge.parser;

import com.qualityos.core.knowledge.KnowledgeDocument;
import com.qualityos.core.knowledge.KnowledgeDocumentStatus;
import com.qualityos.core.knowledge.KnowledgeErrorCode;
import com.qualityos.core.knowledge.KnowledgeException;
import com.qualityos.core.knowledge.QaDocType;
import com.qualityos.knowledge.KnowledgeHash;
import com.qualityos.knowledge.MarkdownAwareChunker;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** 按文档类型选择解析器。PRD 的切分边界交给 {@link MarkdownAwareChunker}，面包屑补到 H1–H3。 */
public final class QaDocumentChunkerRouter {

  private static final String EMPTY_META = "{}";
  private static final String MARKDOWN = "text/markdown";

  private final OpenApiSpecParser openApi = new OpenApiSpecParser();
  private final SqlDdlParser sql = new SqlDdlParser();
  private final DefectHistoryParser defects = new DefectHistoryParser();
  private final CodeSummaryParser code = new CodeSummaryParser();
  private final MarkdownAwareChunker markdown;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：MarkdownAwareChunker 无可变共享状态，本类只调用 chunk，不向外返回该字段。" + "撤销条件：新增返回 markdown 的访问器。")
  public QaDocumentChunkerRouter(MarkdownAwareChunker markdown) {
    this.markdown = markdown == null ? new MarkdownAwareChunker() : markdown;
  }

  public List<QaPreparedChunk> prepare(
      QaDocType type,
      String content,
      String kbId,
      String generationId,
      String documentId,
      String sourceKey) {
    rejectOversized(content);
    if (type == QaDocType.OPENAPI_SPEC) {
      return openApi.parse(content);
    }
    if (type == QaDocType.SQL_DDL) {
      return sql.parse(content);
    }
    if (type == QaDocType.DEFECT_HISTORY) {
      return defects.parse(content);
    }
    if (type == QaDocType.CODE_SUMMARY) {
      return code.parse(content);
    }
    return markdownChunks(content, kbId, generationId, documentId, sourceKey);
  }

  private void rejectOversized(String content) {
    int size = content == null ? 0 : content.getBytes(StandardCharsets.UTF_8).length;
    if (size > BoundedYaml.MAX_PAYLOAD_BYTES) {
      throw new KnowledgeException(KnowledgeErrorCode.DOCUMENT_TOO_LARGE, "文档超过 5 MiB 上限");
    }
  }

  private List<QaPreparedChunk> markdownChunks(
      String content, String kbId, String generationId, String documentId, String sourceKey) {
    Instant now = Instant.now();
    KnowledgeDocument document =
        new KnowledgeDocument(
            documentId,
            kbId,
            sourceKey,
            sourceKey,
            MARKDOWN,
            KnowledgeHash.sha256Hex(content),
            content.getBytes(StandardCharsets.UTF_8).length,
            KnowledgeDocumentStatus.INDEXED,
            null,
            now,
            now);
    ParsedDocument parsed = new ParsedDocument(sourceKey, MARKDOWN, content, List.of());
    List<com.qualityos.core.knowledge.KnowledgeChunk> chunks =
        markdown.chunk(kbId, generationId, document, parsed);
    if (chunks.isEmpty()) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "Markdown 没有可索引的正文");
    }
    List<Integer> endLines =
        chunks.stream().map(com.qualityos.core.knowledge.KnowledgeChunk::endLine).toList();
    java.util.Map<Integer, String> sections = PrdBreadcrumbs.pathsForLines(content, endLines);
    List<QaPreparedChunk> prepared = new ArrayList<>(chunks.size());
    for (com.qualityos.core.knowledge.KnowledgeChunk chunk : chunks) {
      String section = sections.getOrDefault(chunk.endLine(), "");
      if (section.isBlank()) {
        section = chunk.headingPath();
      }
      prepared.add(
          new QaPreparedChunk(
              chunk.content(), section, chunk.startLine(), chunk.endLine(), EMPTY_META));
    }
    return List.copyOf(prepared);
  }
}
