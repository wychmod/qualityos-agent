package com.qualityos.boot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.qualityos.memory.LongTermMemoryStore;
import com.qualityos.memory.store.MarkdownMemoryStore;
import com.qualityos.memory.store.SqliteMemoryStore;
import com.qualityos.storage.memory.MemoryEntryRepository;
import java.nio.file.Path;
import java.time.Clock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;

/** 长期记忆后端装配测试（TC-Q01-02）：仅允许 markdown 与 sqlite；mem0 或未知后端启动即 fail-fast。 */
class MemoryConfigurationTest {

  @TempDir Path tempDir;

  @Test
  @DisplayName("markdown 后端正常装配为 MarkdownMemoryStore")
  void markdownBackendResolvesMarkdownStore() {
    @SuppressWarnings("unchecked")
    ObjectProvider<MemoryEntryRepository> provider = mock(ObjectProvider.class);

    LongTermMemoryStore store =
        MemoryConfiguration.resolveMemoryStore("markdown", tempDir, provider, Clock.systemUTC());

    assertThat(store).isInstanceOf(MarkdownMemoryStore.class);
  }

  @Test
  @DisplayName("sqlite 后端正常装配为 SqliteMemoryStore")
  void sqliteBackendResolvesSqliteStore() {
    @SuppressWarnings("unchecked")
    ObjectProvider<MemoryEntryRepository> provider = mock(ObjectProvider.class);
    MemoryEntryRepository repository = mock(MemoryEntryRepository.class);
    when(provider.getObject()).thenReturn(repository);

    LongTermMemoryStore store =
        MemoryConfiguration.resolveMemoryStore("sqlite", tempDir, provider, Clock.systemUTC());

    assertThat(store).isInstanceOf(SqliteMemoryStore.class);
  }

  @Test
  @DisplayName("TC-Q01-02：配置已下线的 mem0 后端时启动即 fail-fast，不静默回退")
  void mem0BackendFailsFast() {
    @SuppressWarnings("unchecked")
    ObjectProvider<MemoryEntryRepository> provider = mock(ObjectProvider.class);

    assertThatThrownBy(
            () ->
                MemoryConfiguration.resolveMemoryStore(
                    "mem0", tempDir, provider, Clock.systemUTC()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("mem0");
  }

  @Test
  @DisplayName("未知后端名称启动即 fail-fast")
  void unknownBackendFailsFast() {
    @SuppressWarnings("unchecked")
    ObjectProvider<MemoryEntryRepository> provider = mock(ObjectProvider.class);

    assertThatThrownBy(
            () ->
                MemoryConfiguration.resolveMemoryStore(
                    "redis", tempDir, provider, Clock.systemUTC()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("redis");
  }
}
