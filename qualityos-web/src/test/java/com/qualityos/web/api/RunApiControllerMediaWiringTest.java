package com.qualityos.web.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.qualityos.core.agent.AgentService;
import com.qualityos.core.checkpoint.RunCheckpointService;
import com.qualityos.core.interaction.InteractionPolicy;
import com.qualityos.core.interaction.InteractionService;
import com.qualityos.core.media.MediaSecurityValidator;
import com.qualityos.core.media.MediaStore;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.run.RunAuditReader;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.run.RunEventBus;
import com.qualityos.core.run.RunSummaryReader;
import com.qualityos.core.security.DefaultAccessAuthorizer;
import com.qualityos.core.session.SessionManager;
import com.qualityos.web.security.SecurityProperties;
import java.lang.reflect.Field;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.task.AsyncTaskExecutor;

/**
 * PR #58 审查 P0 回归：{@code RunApiController} 的媒体引用器装配必须把 {@code security.enforced} 传下去。
 *
 * <p>为什么需要这条用例：Q04 的 {@code MediaReferenceResolver} 用 {@code enforced} 决定「未绑定会话的附件是否做属主 校验」，而
 * {@code MediaApiSecurityTest} 是直接 {@code new MediaReferenceResolver(store, validator, true)}，
 * 只验证了解析器本身，**没有覆盖 {@code RunApiController} 的装配路径**。Q05 的提交一度把调用点改回两参（{@code enforced ==
 * false}），全量门禁依然全绿，但 enforced 部署下同项目非属主就能引用别人的图片。用「装配后可观察的 {@code enforced} 标志」把它钉死。
 */
class RunApiControllerMediaWiringTest {

  @Test
  @DisplayName("装配回归：security.mode=enforced 时媒体解析器必须带 enforced=true")
  void enforcedSecurityModeWiresOwnerCheckIntoMediaResolver() throws Exception {
    RunApiController controller = assemble("enforced");

    Object resolver = mediaResolverOf(controller);
    assertThat(enforcedOf(resolver)).as("enforced 部署必须做属主校验").isTrue();
  }

  @Test
  @DisplayName("装配回归：security.mode=unauthenticated-local 时媒体解析器 enforced=false（本地口径不变）")
  void localModeWiresEnforcedFalse() throws Exception {
    RunApiController controller = assemble("unauthenticated-local");

    Object resolver = mediaResolverOf(controller);
    assertThat(enforcedOf(resolver)).as("本地无认证模式不做属主校验").isFalse();
  }

  private static RunApiController assemble(String securityMode) {
    ObjectProvider<MediaStore> mediaStore = providerOf(mock(MediaStore.class));
    ObjectProvider<MediaSecurityValidator> validator =
        providerOf(new MediaSecurityValidator(5L * 1024 * 1024, 8));
    return new RunApiController(
        mock(SessionManager.class),
        mock(ProfileRegistry.class),
        mock(AgentService.class),
        mock(RunCoordinator.class),
        mock(RunEventBus.class),
        mock(RunAuditReader.class),
        mock(RunSummaryReader.class),
        new DefaultAccessAuthorizer(false),
        mock(InteractionService.class),
        mock(AsyncTaskExecutor.class),
        new com.fasterxml.jackson.databind.ObjectMapper(),
        new SecurityProperties(securityMode, List.of(), null, null),
        InteractionPolicy.defaults(),
        null,
        mock(RunCheckpointService.class),
        null,
        null,
        mediaStore,
        validator,
        providerOf(null),
        providerOf(null));
  }

  /** 单值 {@code ObjectProvider}：{@code getIfAvailable()} 返回该实例，否则 null。 */
  private static <T> ObjectProvider<T> providerOf(T value) {
    return new ObjectProvider<>() {
      @Override
      public T getObject(Object... args) {
        return value;
      }

      @Override
      public T getIfAvailable() {
        return value;
      }

      @Override
      public T getIfUnique() {
        return value;
      }

      @Override
      public T getObject() {
        return value;
      }
    };
  }

  private static Object mediaResolverOf(RunApiController controller) throws Exception {
    Field field = RunApiController.class.getDeclaredField("mediaReferenceResolver");
    field.setAccessible(true);
    return field.get(controller);
  }

  private static boolean enforcedOf(Object resolver) throws Exception {
    Field field = resolver.getClass().getDeclaredField("enforced");
    field.setAccessible(true);
    return (boolean) field.get(resolver);
  }
}
