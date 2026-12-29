package com.qualityos.knowledge;

import com.qualityos.core.knowledge.ChunkStore.KeywordMatch;
import com.qualityos.core.knowledge.ChunkStore.VectorMatch;
import com.qualityos.core.knowledge.KnowledgeChunk;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 关键词与向量两路的倒数排名融合。k 与 063 检索默认一致。 */
final class QaRanker {

  static final int RRF_K = 60;

  private QaRanker() {}

  static List<Ranked> fuse(List<KeywordMatch> keywords, List<VectorMatch> vectors) {
    Map<String, Ranked> byId = new LinkedHashMap<>();
    addKeywords(byId, keywords);
    addVectors(byId, vectors);
    List<Ranked> ranked = new ArrayList<>(byId.values());
    for (Ranked row : ranked) {
      row.finish();
    }
    ranked.sort(
        Comparator.comparingDouble(Ranked::score).reversed().thenComparing(Ranked::chunkId));
    return List.copyOf(ranked);
  }

  private static void addKeywords(Map<String, Ranked> byId, List<KeywordMatch> keywords) {
    if (keywords == null) {
      return;
    }
    int rank = 1;
    for (KeywordMatch match : keywords) {
      Ranked row = byId.computeIfAbsent(match.chunk().id(), id -> new Ranked(match.chunk()));
      row.keywordRank = rank;
      rank++;
    }
  }

  private static void addVectors(Map<String, Ranked> byId, List<VectorMatch> vectors) {
    if (vectors == null) {
      return;
    }
    int rank = 1;
    for (VectorMatch match : vectors) {
      Ranked row = byId.computeIfAbsent(match.chunk().id(), id -> new Ranked(match.chunk()));
      row.vectorRank = rank;
      rank++;
    }
  }

  static final class Ranked {
    private final KnowledgeChunk chunk;
    private int keywordRank;
    private int vectorRank;
    private double score;

    private Ranked(KnowledgeChunk chunk) {
      this.chunk = chunk;
    }

    private void finish() {
      double fused = 0.0d;
      if (keywordRank > 0) {
        fused += 1.0d / (RRF_K + keywordRank);
      }
      if (vectorRank > 0) {
        fused += 1.0d / (RRF_K + vectorRank);
      }
      this.score = fused;
    }

    KnowledgeChunk chunk() {
      return chunk;
    }

    String chunkId() {
      return chunk.id();
    }

    double score() {
      return score;
    }
  }
}
