package com.qualityos.web.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.qualityos.core.media.MediaAttachment;
import com.qualityos.core.media.MediaSecurityValidator;
import com.qualityos.core.media.MediaStore;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.security.DefaultAccessAuthorizer;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.security.PrincipalType;
import com.qualityos.core.session.Session;
import com.qualityos.core.session.SessionManager;
import com.qualityos.web.GlobalExceptionHandler;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * PRD-Q04 / TC-Q04-04：媒体安全边界（6 类负例）。
 *
 * <ol>
 *   <li>伪造 {@code .png}（内容其实是脚本）→ 400；
 *   <li>超过 {@code maxBytes} → 400；
 *   <li>单请求超过图片张数上限 → 400；
 *   <li>跨项目读 {@code GET /api/v1/media/{id}} → 403；
 *   <li>运行 / 消息请求携带跨项目或跨会话的 {@code mediaId} → 403；
 *   <li>路径穿越形态的 {@code mediaId} → 400。
 * </ol>
 *
 * <p>全部断言「未发生存储写入 / 未受理运行」，因此等价于「零模型调用、零审计行」。
 */
class MediaApiSecurityTest {

  private static final byte[] VALID_PNG =
      concat(
          new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A},
          "png".getBytes(StandardCharsets.US_ASCII));
  private static final byte[] SPOOFED_PNG =
      "<script>alert('x')</script>".getBytes(StandardCharsets.UTF_8);

  private static final Principal ALICE =
      new Principal(
          "alice", PrincipalType.USER, Set.of("USER"), Set.of(), Set.of("*"), Set.of("*"));

  private final MediaSecurityValidator validator = new MediaSecurityValidator(1024, 8);

  private MediaStore mediaStore;
  private SessionManager sessionManager;
  private MockMvc mvc;
  private PrincipalContext.Scope principalScope;

  @BeforeEach
  void setUp() {
    mediaStore = mock(MediaStore.class);
    sessionManager = mock(SessionManager.class);
    MediaApiController controller =
        new MediaApiController(
            mediaStore, validator, sessionManager, new DefaultAccessAuthorizer(false), false);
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
      principalScope = null;
    }
    PrincipalContext.clear();
    ProjectContextHolder.clear();
  }

  @Test
  @DisplayName("TC-Q04-04①：伪造 .png（内容为脚本）→ 400，零存储写入")
  void spoofedPngIsRejected() throws Exception {
    MockMultipartFile file = new MockMultipartFile("file", "fake.png", "image/png", SPOOFED_PNG);

    mvc.perform(multipart("/api/v1/media").file(file))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(400));

    verify(mediaStore, never()).save(any());
  }

  @Test
  @DisplayName("TC-Q04-04②：超过 maxBytes → 400，零存储写入")
  void oversizedIsRejected() throws Exception {
    byte[] oversized = new byte[2048];
    System.arraycopy(VALID_PNG, 0, oversized, 0, VALID_PNG.length);
    MockMultipartFile file = new MockMultipartFile("file", "big.png", "image/png", oversized);

    mvc.perform(multipart("/api/v1/media").file(file))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(400));

    verify(mediaStore, never()).save(any());
  }

  @Test
  @DisplayName("TC-Q04-04③：单请求超过图片张数上限 → 400（解析器层直接拒绝）")
  void tooManyMediaIdsIsRejected() {
    List<String> tooMany =
        java.util.stream.IntStream.rangeClosed(1, 9)
            .mapToObj(index -> String.format("med_%016x", index))
            .toList();
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> validator.validateRequestMediaIds(tooMany))
        .isInstanceOf(com.qualityos.core.media.MediaValidationException.class)
        .extracting(error -> ((com.qualityos.core.media.MediaValidationException) error).reason())
        .isEqualTo(com.qualityos.core.media.MediaValidationException.Reason.TOO_MANY);
  }

  @Test
  @DisplayName("TC-Q04-04④：令牌 B（仅授权 proj-B/fat）读 proj-A/fat 的 mediaId → 403")
  void crossProjectDownloadIsForbidden() throws Exception {
    String mediaId = "med_0123456789abcdef";
    MediaAttachment attachment =
        new MediaAttachment(
            mediaId,
            "proj-a",
            "fat",
            null,
            null,
            "alice",
            "image/png",
            VALID_PNG.length,
            "0".repeat(64),
            "proj-A/fat/" + mediaId + ".png",
            Instant.EPOCH);
    when(mediaStore.find(mediaId)).thenReturn(Optional.of(attachment));
    Principal bobScoped =
        new Principal(
            "bob", PrincipalType.USER, Set.of("USER"), Set.of(), Set.of("proj-b"), Set.of("fat"));

    try (PrincipalContext.Scope ignored = PrincipalContext.open(bobScoped);
        ProjectContextHolder.Scope scope =
            ProjectContextHolder.open(new ProjectContext("proj-b", "fat"))) {
      mvc.perform(get("/api/v1/media/{mediaId}", mediaId))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.code").value(403));
    }
  }

  @Test
  @DisplayName("TC-Q04-04④ 正例：同项目令牌可读到图片，且带 nosniff / no-store 头")
  void sameProjectDownloadIsAllowedWithSecurityHeaders() throws Exception {
    String mediaId = "med_0123456789abcdef";
    MediaAttachment attachment =
        new MediaAttachment(
            mediaId,
            "proj-a",
            "fat",
            null,
            null,
            "alice",
            "image/png",
            VALID_PNG.length,
            "0".repeat(64),
            "proj-A/fat/" + mediaId + ".png",
            Instant.EPOCH);
    when(mediaStore.find(mediaId)).thenReturn(Optional.of(attachment));
    when(mediaStore.openStream(attachment)).thenReturn(new ByteArrayInputStream(VALID_PNG));

    try (ProjectContextHolder.Scope scope =
        ProjectContextHolder.open(new ProjectContext("proj-a", "fat"))) {
      mvc.perform(get("/api/v1/media/{mediaId}", mediaId))
          .andExpect(status().isOk())
          .andExpect(header().string("X-Content-Type-Options", "nosniff"))
          .andExpect(header().string("Cache-Control", "no-store"))
          .andExpect(header().string("Content-Type", "image/png"));
    }
  }

  @Test
  @DisplayName("TC-Q04-04⑥：路径穿越形态的 mediaId → 400/404，零存储访问")
  void pathTraversalMediaIdIsRejected() throws Exception {
    // 说明：Spring 6 的 PathPattern 在路由层就拒绝 `..` 段（直接 404，控制器根本不会被调用）；
    // 这里按任务口径接受 400 或 404 —— 关键是「绝不落到存储 / 文件系统」。
    int status =
        mvc.perform(get("/api/v1/media/{mediaId}", "../../etc/passwd"))
            .andReturn()
            .getResponse()
            .getStatus();
    assertThat(status).isIn(400, 404);

    // 编码成单段的穿越形态（%2F 后仍是单段）必须走到控制器的格式校验并 400。
    mvc.perform(get("/api/v1/media/{mediaId}", "..%2F..%2Fetc%2Fpasswd"))
        .andExpect(status().isBadRequest());

    verify(mediaStore, never()).find(anyString());
  }

  @Test
  @DisplayName("TC-Q04-04⑥ 变体：合法形态但不存在的 mediaId → 404，且不读文件")
  void unknownMediaIdIsNotFound() throws Exception {
    when(mediaStore.find("med_0123456789abcdef")).thenReturn(Optional.empty());

    mvc.perform(get("/api/v1/media/{mediaId}", "med_0123456789abcdef"))
        .andExpect(status().isNotFound());

    verify(mediaStore, never()).openStream(any());
  }

  @Test
  @DisplayName("TC-Q04-04⑤：跨会话媒体引用 → 403（解析器层）")
  void crossSessionMediaReferenceIsForbidden() {
    String mediaId = "med_0123456789abcdef";
    MediaAttachment attachment =
        new MediaAttachment(
            mediaId,
            "proj-a",
            "fat",
            "session-other",
            null,
            "alice",
            "image/png",
            VALID_PNG.length,
            "0".repeat(64),
            "proj-A/fat/" + mediaId + ".png",
            Instant.EPOCH);
    when(mediaStore.findScoped(mediaId, "proj-a", "fat")).thenReturn(Optional.of(attachment));
    MediaReferenceResolver resolver = new MediaReferenceResolver(mediaStore, validator);

    try (ProjectContextHolder.Scope scope =
        ProjectContextHolder.open(new ProjectContext("proj-a", "fat"))) {
      org.assertj.core.api.Assertions.assertThatThrownBy(
              () -> resolver.resolve(List.of(mediaId), "session-target", ALICE))
          .isInstanceOf(com.qualityos.core.security.ForbiddenException.class);
    }
  }

  @Test
  @DisplayName("TC-Q04-04⑤：跨项目 mediaId → 404（不区分不存在与不属于你，避免探测）")
  void crossProjectMediaReferenceIsNotFound() {
    String mediaId = "med_0123456789abcdef";
    when(mediaStore.findScoped(mediaId, "proj-a", "fat")).thenReturn(Optional.empty());
    MediaReferenceResolver resolver = new MediaReferenceResolver(mediaStore, validator);

    try (ProjectContextHolder.Scope scope =
        ProjectContextHolder.open(new ProjectContext("proj-a", "fat"))) {
      org.assertj.core.api.Assertions.assertThatThrownBy(
              () -> resolver.resolve(List.of(mediaId), null, ALICE))
          .isInstanceOf(com.qualityos.core.media.MediaValidationException.class)
          .extracting(error -> ((com.qualityos.core.media.MediaValidationException) error).reason())
          .isEqualTo(com.qualityos.core.media.MediaValidationException.Reason.NOT_FOUND);
    }
  }

  @Test
  @DisplayName("上传带 sessionId 且会话越权 → 403，零存储写入")
  void uploadWithUnauthorizedSessionIsForbidden() throws Exception {
    Session session =
        Session.rehydrate(
            "s-1",
            "agent",
            "web",
            "bob",
            "active",
            Instant.EPOCH,
            Instant.EPOCH,
            List.of(),
            "bob",
            com.qualityos.core.security.SessionVisibility.PROTECTED,
            0L,
            "proj-a",
            "fat");
    when(sessionManager.get("s-1")).thenReturn(Optional.of(session));

    MockMultipartFile file = new MockMultipartFile("file", "ok.png", "image/png", VALID_PNG);
    try (ProjectContextHolder.Scope scope =
        ProjectContextHolder.open(new ProjectContext("proj-a", "fat"))) {
      mvc.perform(
              multipart("/api/v1/media")
                  .file(file)
                  .param("sessionId", "s-1")
                  .contentType(MediaType.MULTIPART_FORM_DATA))
          .andExpect(status().isForbidden());
    }

    verify(mediaStore, never()).save(any());
  }

  @Test
  @DisplayName("合法 PNG → 201，响应只含元数据（无 Base64 字段）")
  void validPngUploadReturnsMetadataOnly() throws Exception {
    MediaAttachment saved =
        new MediaAttachment(
            "med_0123456789abcdef",
            "proj-a",
            "fat",
            null,
            null,
            "alice",
            "image/png",
            VALID_PNG.length,
            "f".repeat(64),
            "proj-A/fat/med_0123456789abcdef.png",
            Instant.EPOCH);
    when(mediaStore.save(any())).thenReturn(saved);

    MockMultipartFile file = new MockMultipartFile("file", "ok.png", "image/png", VALID_PNG);
    try (ProjectContextHolder.Scope scope =
        ProjectContextHolder.open(new ProjectContext("proj-a", "fat"))) {
      mvc.perform(multipart("/api/v1/media").file(file))
          .andExpect(status().isCreated())
          .andExpect(jsonPath("$.data.mediaId").value("med_0123456789abcdef"))
          .andExpect(jsonPath("$.data.mimeType").value("image/png"))
          .andExpect(jsonPath("$.data.sha256").value("f".repeat(64)))
          .andExpect(jsonPath("$.data.base64").doesNotExist());
    }
  }

  private static byte[] concat(byte[] first, byte[] second) {
    byte[] joined = new byte[first.length + second.length];
    System.arraycopy(first, 0, joined, 0, first.length);
    System.arraycopy(second, 0, joined, first.length, second.length);
    return joined;
  }
}
