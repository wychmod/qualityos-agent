package com.qualityos.web.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.qualityos.core.artifact.ArtifactBlobStore;
import com.qualityos.core.artifact.ArtifactCategory;
import com.qualityos.core.artifact.ArtifactObjectState;
import com.qualityos.core.artifact.ArtifactRetentionMode;
import com.qualityos.core.artifact.ArtifactStatus;
import com.qualityos.core.artifact.ArtifactStore;
import com.qualityos.core.artifact.TemporaryArtifact;
import com.qualityos.core.artifact.TestEvidence;
import com.qualityos.core.artifact.TestEvidenceStore;
import com.qualityos.core.security.DefaultAccessAuthorizer;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.security.PrincipalType;
import com.qualityos.web.GlobalExceptionHandler;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** PRD-Q05：{@code POST /api/v1/evidences} 的 HTTP 契约与回滚回归。 */
class TestEvidenceApiControllerTest {

  private static final Instant NOW = Instant.parse("2026-12-29T10:00:00Z");
  private static final Principal ALICE =
      new Principal(
          "alice", PrincipalType.USER, Set.of("USER"), Set.of(), Set.of("*"), Set.of("*"));

  private TestEvidenceStore evidenceStore;
  private ArtifactStore artifactStore;
  private ArtifactBlobStore blobStore;
  private MockMvc mvc;
  private PrincipalContext.Scope principalScope;

  @BeforeEach
  void setUp() {
    evidenceStore = mock(TestEvidenceStore.class);
    artifactStore = mock(ArtifactStore.class);
    blobStore = mock(ArtifactBlobStore.class);
    when(blobStore.backend()).thenReturn(TestEvidence.BACKEND_LOCAL);
    when(blobStore.put(anyString(), any(), anyString()))
        .thenReturn(new ArtifactBlobStore.PutResult(3L, "abc123"));
    when(artifactStore.insert(any(), any())).thenReturn(artifact("art_test_1"));
    when(evidenceStore.insert(any())).thenAnswer(invocation -> invocation.getArgument(0));

    TestEvidenceApiController controller =
        new TestEvidenceApiController(
            evidenceStore,
            artifactStore,
            blobStore,
            null,
            new DefaultAccessAuthorizer(false),
            false,
            Clock.fixed(NOW, ZoneOffset.UTC),
            null);
    mvc =
        MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    principalScope = PrincipalContext.open(ALICE);
  }

  @AfterEach
  void tearDown() {
    if (principalScope != null) {
      principalScope.close();
    }
    PrincipalContext.clear();
  }

  @Test
  @DisplayName("登记成功 201：产物行落 TEST_EVIDENCE + PERMANENT，buildId/caseId 去空白")
  void uploadRegistersPermanentEvidence() throws Exception {
    MockMultipartFile file =
        new MockMultipartFile(
            "file", "shot.png", "image/png", "png".getBytes(StandardCharsets.UTF_8));

    mvc.perform(
            multipart("/api/v1/evidences")
                .file(file)
                .param("evidenceType", "SCREENSHOT")
                .param("buildId", "  B-1001  ")
                .param("caseId", "C-42"))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.data.buildId").value("B-1001"))
        .andExpect(jsonPath("$.data.caseId").value("C-42"))
        .andExpect(jsonPath("$.data.mimeType").value("image/png"));

    ArgumentCaptor<TemporaryArtifact> artifactCaptor =
        ArgumentCaptor.forClass(TemporaryArtifact.class);
    verify(artifactStore).insert(artifactCaptor.capture(), any());
    assertThat(artifactCaptor.getValue().category()).isEqualTo(ArtifactCategory.TEST_EVIDENCE);
    assertThat(artifactCaptor.getValue().retentionMode())
        .isEqualTo(ArtifactRetentionMode.PERMANENT);

    ArgumentCaptor<TestEvidence> evidenceCaptor = ArgumentCaptor.forClass(TestEvidence.class);
    verify(evidenceStore).insert(evidenceCaptor.capture());
    assertThat(evidenceCaptor.getValue().artifactId()).isEqualTo("art_test_1");
    assertThat(evidenceCaptor.getValue().buildId()).isEqualTo("B-1001");
  }

  @Test
  @DisplayName("证据行写入失败：删除已提交的产物行与已写 blob，不留孤儿")
  void evidenceInsertFailureRollsBackArtifactRowAndBlob() throws Exception {
    when(evidenceStore.insert(any())).thenThrow(new IllegalStateException("evidence boom"));
    MockMultipartFile file =
        new MockMultipartFile(
            "file", "shot.png", "image/png", "png".getBytes(StandardCharsets.UTF_8));

    mvc.perform(multipart("/api/v1/evidences").file(file).param("evidenceType", "SCREENSHOT"))
        .andExpect(status().isInternalServerError());

    ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
    verify(blobStore).put(keyCaptor.capture(), any(), anyString());
    verify(blobStore).delete(keyCaptor.getValue());
    verify(artifactStore).remove("art_test_1");
  }

  @Test
  @DisplayName("产物行写入失败：只删除已写 blob，不尝试删不存在的产物行")
  void artifactInsertFailureDeletesBlobOnly() throws Exception {
    when(artifactStore.insert(any(), any())).thenThrow(new IllegalStateException("artifact boom"));
    MockMultipartFile file =
        new MockMultipartFile(
            "file", "shot.png", "image/png", "png".getBytes(StandardCharsets.UTF_8));

    mvc.perform(multipart("/api/v1/evidences").file(file).param("evidenceType", "SCREENSHOT"))
        .andExpect(status().isInternalServerError());

    ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
    verify(blobStore).put(keyCaptor.capture(), any(), anyString());
    verify(blobStore).delete(keyCaptor.getValue());
    verify(artifactStore, never()).remove(anyString());
    verify(evidenceStore, never()).insert(any());
  }

  @Test
  @DisplayName("buildId / caseId 超过 128 字符返回 400，零 blob 写入、零产物行")
  void tooLongLabelsAreRejectedBeforeBlobPut() throws Exception {
    MockMultipartFile file =
        new MockMultipartFile(
            "file", "shot.png", "image/png", "png".getBytes(StandardCharsets.UTF_8));

    mvc.perform(
            multipart("/api/v1/evidences")
                .file(file)
                .param("evidenceType", "SCREENSHOT")
                .param("buildId", "b".repeat(129)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("buildId")));

    mvc.perform(
            multipart("/api/v1/evidences")
                .file(file)
                .param("evidenceType", "SCREENSHOT")
                .param("caseId", "c".repeat(129)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("caseId")));

    verify(blobStore, never()).put(anyString(), any(), anyString());
    verify(artifactStore, never()).insert(any(), any());
  }

  @Test
  @DisplayName("非法 / 超长 MIME 返回 400，零 blob 写入")
  void invalidOrTooLongMimeIsRejectedBeforeBlobPut() throws Exception {
    MockMultipartFile badMime =
        new MockMultipartFile(
            "file", "shot.bin", "not a valid mime", "png".getBytes(StandardCharsets.UTF_8));
    mvc.perform(multipart("/api/v1/evidences").file(badMime).param("evidenceType", "SCREENSHOT"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("MIME")));

    String longMime = "application/" + "x".repeat(129);
    MockMultipartFile hugeMime =
        new MockMultipartFile("file", "shot.bin", longMime, "png".getBytes(StandardCharsets.UTF_8));
    mvc.perform(multipart("/api/v1/evidences").file(hugeMime).param("evidenceType", "SCREENSHOT"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("MIME")));

    verify(blobStore, never()).put(anyString(), any(), anyString());
  }

  @Test
  @DisplayName("证据上传上限与 Spring multipart 的 25MB 对齐")
  void evidenceLimitMatchesMultipartLimit() {
    assertThat(TestEvidenceApiController.MAX_EVIDENCE_BYTES).isEqualTo(25L * 1024L * 1024L);
  }

  private static TemporaryArtifact artifact(String artifactId) {
    return new TemporaryArtifact(
        artifactId,
        "default",
        ArtifactCategory.TEST_EVIDENCE,
        "default/local/ev_1",
        "run-1",
        "ev_1",
        "evidence:default:local",
        3L,
        "abc123",
        "local:default/local/ev_1",
        NOW,
        null,
        null,
        ArtifactStatus.ACTIVE,
        ArtifactObjectState.PRESENT,
        0L,
        null,
        null,
        ArtifactRetentionMode.PERMANENT);
  }
}
