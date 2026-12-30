package com.qualityos.memory.store;

import static org.assertj.core.api.Assertions.assertThat;

import com.qualityos.core.memory.MemoryCategory;
import com.qualityos.core.memory.MemoryEntryRecord;
import com.qualityos.core.memory.MemoryFactMetadata;
import com.qualityos.core.memory.MemoryFactScope;
import com.qualityos.core.memory.MemoryReconciliationProbe;
import com.qualityos.core.profile.Profile;
import com.qualityos.memory.MemoryScope;
import com.qualityos.memory.MemoryServiceImpl;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** TC-027-04 / TC-027-05：两档受支持后端（Markdown / SQLite）旧格式兼容、save_memory / recall_memory 回归与作废验证。 */
class ThreeBackendCompatibilityTest {

  private static final Instant NOW = Instant.parse("2026-12-03T04:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final String PROFILE = "agent-a";
  private static final Profile PROFILE_OBJ =
      new Profile(
          PROFILE, null, null, null, List.of(), List.of(), List.of(), List.of(), List.of(), null);

  @Nested
  @DisplayName("Markdown")
  class Markdown {

    @TempDir Path tempDir;

    @Test
    @DisplayName("旧格式无注释行按无过期未作废解析，save_memory / recall_memory 回归")
    void legacyFormatCompatible() throws Exception {
      Path dir = tempDir.resolve("memory").resolve(PROFILE);
      Files.createDirectories(dir);
      Files.writeString(
          dir.resolve("MEMORY.md"),
          "## 核心记忆\n- [2026-10-10] 用户偏好 Java 21\n## 归档记忆\n- [2026-10-12] 发布窗口每周二\n",
          StandardCharsets.UTF_8);
      MarkdownMemoryStore store = new MarkdownMemoryStore(tempDir, CLOCK);

      MemoryServiceImpl service = new MemoryServiceImpl(store, CLOCK);
      service.remember("新的归档事实", MemoryScope.ARCHIVAL, PROFILE_OBJ);
      List<String> hits = service.recall("新的归档", PROFILE_OBJ);

      assertThat(hits).isNotEmpty();
      assertThat(store.load(PROFILE)).contains("用户偏好 Java 21").contains("发布窗口每周二");
    }

    @Test
    @DisplayName("带元信息写入后可读出来源、分类、关联键与时间")
    void metadataRoundTrip() {
      MarkdownMemoryStore store = new MarkdownMemoryStore(tempDir, CLOCK);
      String entryId =
          store.appendWithMetadata(
              "统一使用 ReentrantLock",
              MemoryScope.CORE,
              PROFILE,
              new MemoryFactMetadata(
                  "mc_1",
                  "cid-1",
                  "run-1",
                  "web:u1:agent-a",
                  MemoryCategory.CONVENTION,
                  NOW.plusSeconds(86400),
                  "admin-1",
                  NOW,
                  null,
                  null));

      MemoryEntryRecord record =
          store.loadEntries(PROFILE, false).stream()
              .filter(r -> entryId.equals(r.entryId()))
              .findFirst()
              .orElseThrow();
      assertThat(record.scope()).isEqualTo(MemoryFactScope.CORE);
      assertThat(record.metadata().sourceRunId()).isEqualTo("run-1");
      assertThat(record.metadata().correlationId()).isEqualTo("cid-1");
      assertThat(record.metadata().category()).isEqualTo(MemoryCategory.CONVENTION);
      // 渲染进提示词时剥离内部注释
      assertThat(store.load(PROFILE)).doesNotContain("qualityos:mem");
    }

    @Test
    @DisplayName("探针按关系键命中；授权作废后不再注入")
    void probeAndInvalidate() {
      MarkdownMemoryStore store = new MarkdownMemoryStore(tempDir, CLOCK);
      String entryId =
          store.appendWithMetadata(
              "待作废事实",
              MemoryScope.ARCHIVAL,
              PROFILE,
              new MemoryFactMetadata(
                  "mc_2",
                  "cid-2",
                  null,
                  null,
                  MemoryCategory.FACT,
                  null,
                  "admin-1",
                  NOW,
                  null,
                  null));

      MemoryReconciliationProbe.ProbeResult probe =
          store.probeByCorrelationId(PROFILE, MemoryScope.ARCHIVAL, "cid-2");
      assertThat(probe.outcome()).isEqualTo(MemoryReconciliationProbe.ProbeOutcome.FOUND);
      assertThat(probe.entryId()).isEqualTo(entryId);

      assertThat(store.invalidateEntry(PROFILE, entryId, "admin-2", NOW)).isTrue();
      assertThat(store.load(PROFILE)).doesNotContain("待作废事实");
      assertThat(store.loadEntries(PROFILE, true)).anyMatch(r -> r.isInvalidated());

      // 跨 Agent 作废被拒
      assertThat(store.invalidateEntry("other", entryId, "admin-2", NOW)).isFalse();
    }

    @Test
    @DisplayName("正文含注释分隔符不会破坏元信息结构，也不会吞掉正文")
    void contentWithCommentDelimiters() {
      MarkdownMemoryStore store = new MarkdownMemoryStore(tempDir, CLOCK);
      String tricky = "注意 <!-- 注释 --> 与 --> 都要保留";
      store.appendWithMetadata(
          tricky,
          MemoryScope.CORE,
          PROFILE,
          new MemoryFactMetadata(
              "mc_x", "cid-x", null, null, MemoryCategory.FACT, null, "admin-1", NOW, null, null));

      String loaded = store.load(PROFILE);
      // 正文保留（注释边界被转义为实体），且内部元信息注释不泄露进提示词。
      assertThat(loaded).contains("注意").contains("都要保留");
      assertThat(loaded).doesNotContain("qualityos:mem");
      // 再读一次确保解析不会把正文截断成空
      assertThat(store.loadEntries(PROFILE, false)).anyMatch(r -> r.content().contains("都要保留"));
    }

    @Test
    @DisplayName("非法元信息 JSON 时保留整行正文，不静默截断")
    void malformedMetaKeepsFullLine() throws Exception {
      Path dir = tempDir.resolve("memory").resolve(PROFILE);
      Files.createDirectories(dir);
      Files.writeString(
          dir.resolve("MEMORY.md"),
          "## 核心记忆\n- [2026-10-10] 重要事实 <!-- qualityos:mem {not-json} -->\n## 归档记忆\n",
          StandardCharsets.UTF_8);
      MarkdownMemoryStore store = new MarkdownMemoryStore(tempDir, CLOCK);

      assertThat(store.load(PROFILE)).contains("重要事实");
    }

    @Test
    @DisplayName("Q01：历史 sableos:mem 元信息仍按完整元信息解析，且渲染时不泄露注释")
    void legacySableosMetaMarkerStillParsed() throws Exception {
      // Q01 把写路径标记从 <!-- sableos:mem --> 改为 <!-- qualityos:mem -->；
      // research.md D-05 明确要求「读路径同时兼容旧标记，以防历史 markdown 记忆损坏」。
      Path dir = tempDir.resolve("memory").resolve(PROFILE);
      Files.createDirectories(dir);
      String legacyJson =
          "{\"id\":\"mem_legacy1\",\"cid\":\"cid-legacy\",\"run\":\"run-legacy\","
              + "\"cat\":\"CONVENTION\",\"by\":\"admin-1\",\"at\":\""
              + NOW
              + "\"}";
      Files.writeString(
          dir.resolve("MEMORY.md"),
          "## 核心记忆\n"
              + "- [2026-10-10] Q01 前写入的核心事实 <!-- sableos:mem "
              + legacyJson
              + " -->\n"
              + "## 归档记忆\n"
              + "- [2026-10-12] Q01 前写入的归档事实 <!-- sableos:mem {\"id\":\"mem_legacy2\"} -->\n",
          StandardCharsets.UTF_8);

      MarkdownMemoryStore store = new MarkdownMemoryStore(tempDir, CLOCK);

      // 1) 渲染进提示词时不能把旧注释原样泄露给模型。
      String rendered = store.load(PROFILE);
      assertThat(rendered).contains("Q01 前写入的核心事实").contains("Q01 前写入的归档事实");
      assertThat(rendered).doesNotContain("sableos:mem").doesNotContain("qualityos:mem");

      // 2) 元信息必须仍被解析出来：条目 ID、关联键、分类、来源运行。
      List<MemoryEntryRecord> entries = store.loadEntries(PROFILE, true);
      MemoryEntryRecord core =
          entries.stream()
              .filter(r -> r.content().contains("Q01 前写入的核心事实"))
              .findFirst()
              .orElseThrow();
      assertThat(core.entryId()).isEqualTo("mem_legacy1");
      assertThat(core.metadata().correlationId()).isEqualTo("cid-legacy");
      assertThat(core.metadata().sourceRunId()).isEqualTo("run-legacy");
      assertThat(core.metadata().category()).isEqualTo(MemoryCategory.CONVENTION);

      // 3) 按关联键回查探针必须命中旧标记行（否则重启对账会误判 NOT_FOUND 后盲目追加）。
      assertThat(store.probeByCorrelationId(PROFILE, MemoryScope.CORE, "cid-legacy").outcome())
          .isEqualTo(MemoryReconciliationProbe.ProbeOutcome.FOUND);
    }

    @Test
    @DisplayName("过期核心事实保留原文并标注；过期归档不注入")
    void expiredFacts() {
      MarkdownMemoryStore store = new MarkdownMemoryStore(tempDir, CLOCK);
      store.appendWithMetadata(
          "旧核心事实",
          MemoryScope.CORE,
          PROFILE,
          new MemoryFactMetadata(
              null, null, null, null, null, NOW.minusSeconds(60), null, null, null, null));
      store.appendWithMetadata(
          "旧归档事实",
          MemoryScope.ARCHIVAL,
          PROFILE,
          new MemoryFactMetadata(
              null, null, null, null, null, NOW.minusSeconds(60), null, null, null, null));

      String loaded = store.load(PROFILE);

      assertThat(loaded).contains("旧核心事实").contains("已过期·待复核");
      assertThat(loaded).doesNotContain("旧归档事实");
    }
  }
}
