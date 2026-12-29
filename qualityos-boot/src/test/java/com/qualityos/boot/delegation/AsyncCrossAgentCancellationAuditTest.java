package com.qualityos.boot.delegation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.qualityos.core.delegation.DelegationMode;
import com.qualityos.core.delegation.WorkOrder;
import com.qualityos.core.delegation.WorkOrderOutcome;
import com.qualityos.core.delegation.WorkOrderRequest;
import com.qualityos.core.delegation.WorkOrderStatus;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.run.RunContext;
import com.qualityos.core.run.SessionAuditReader;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.trace.TraceContext;
import com.qualityos.web.api.AuditQueryApiController;
import com.qualityos.web.api.dto.TraceAuditView;
import com.qualityos.web.api.dto.WorkOrderView;
import com.qualityos.web.common.ApiResponse;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;

/** TC-Q06-06：父运行取消两张异步跨 Agent 工单，审计按 trace 收回父子链路。 */
class AsyncCrossAgentCancellationAuditTest {

  private static final String PARENT = "reviewer";
  private static final String CHILD = "explorer";

  @TempDir java.nio.file.Path tempDir;

  private DelegationBootSupport support;

  @AfterEach
  void tearDown() {
    if (support != null) {
      support.close();
    }
  }

  @Test
  @DisplayName("TC-Q06-06 取消父运行后两张异步工单都是 CANCELLED，审计能对上链路")
  void parentCancelCascadesAndAuditShowsChain() throws Exception {
    support = new DelegationBootSupport(tempDir);
    Profile parent =
        DelegationBootSupport.profile(
            PARENT,
            List.of("read_file", "grep"),
            DelegationBootSupport.delegation(
                2,
                true,
                Set.of("read_file"),
                List.of(new Profile.DelegationTargetRule(CHILD, Set.of("read_file"), Set.of()))));
    Profile child =
        DelegationBootSupport.profile(
            CHILD, List.of("read_file", "grep"), Profile.DelegationConfig.DISABLED);
    support.install(DelegationBootSupport.crossAgentRead(true), null, parent, child);
    CountDownLatch entered = new CountDownLatch(2);
    AtomicBoolean stop = new AtomicBoolean();
    support.behavior(
        (harness, runId, context) -> {
          entered.countDown();
          long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
          while (System.nanoTime() < deadline) {
            if (context.cancellationToken() != null && context.cancellationToken().isCancelled()) {
              harness.coordinator.cancel(runId);
              return "";
            }
            if (stop.get()) {
              harness.coordinator.cancel(runId);
              return "";
            }
            Thread.sleep(20L);
          }
          harness.coordinator.complete(runId);
          return "";
        });

    try (TraceContext.Scope ignored = TraceContext.openRoot("test");
        PrincipalContext.Scope principal =
            PrincipalContext.open(DelegationBootSupport.principal());
        RunContext.Scope run = support.openParent("run-async", PARENT);
        DelegationBootSupport.ProfileScope profile = support.openProfile(PARENT)) {
      String traceId = TraceContext.traceId();
      WorkOrderOutcome first = support.service.dispatch(asyncRequest("key-async-1"));
      WorkOrderOutcome second = support.service.dispatch(asyncRequest("key-async-2"));
      assertThat(first.workOrder().status()).isEqualTo(WorkOrderStatus.RUNNING);
      assertThat(second.workOrder().status()).isEqualTo(WorkOrderStatus.RUNNING);
      assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();

      support.coordinator.cancel("run-async");
      stop.set(true);
      awaitCancelled(first.workOrder().workOrderId());
      awaitCancelled(second.workOrder().workOrderId());

      AuditQueryApiController controller = controller();
      ApiResponse<TraceAuditView> response = controller.byTrace(traceId, 50, null, 50, null);
      List<WorkOrderView> orders = response.getData().workOrders();
      assertThat(orders).hasSize(2);
      assertThat(orders)
          .allSatisfy(
              order -> {
                assertThat(order.parentRunId()).isEqualTo("run-async");
                assertThat(order.delegationChain()).containsExactly(PARENT, CHILD);
                assertThat(order.executionBackend()).isEqualTo("local");
                assertThat(order.status()).isEqualTo(WorkOrderStatus.CANCELLED.name());
              });
      assertThat(orders)
          .extracting(WorkOrderView::childRunId)
          .containsExactlyInAnyOrder(
              first.workOrder().childRunId(), second.workOrder().childRunId());
    }
  }

  private void awaitCancelled(String workOrderId) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < deadline) {
      WorkOrder order = support.workOrders.findById(workOrderId).orElseThrow();
      if (order.status() == WorkOrderStatus.CANCELLED) {
        return;
      }
      Thread.sleep(20L);
    }
    assertThat(support.workOrders.findById(workOrderId).orElseThrow().status())
        .isEqualTo(WorkOrderStatus.CANCELLED);
  }

  private AuditQueryApiController controller() {
    SessionAuditReader reader = mock(SessionAuditReader.class);
    when(reader.readByTraceId(any(), any(), any()))
        .thenReturn(
            new SessionAuditReader.AuditPage(
                SessionAuditReader.AuditSlice.empty(),
                SessionAuditReader.AuditSlice.empty(),
                SessionAuditReader.AuditUsage.aggregate(List.of())));
    com.qualityos.core.security.AccessAuthorizer authorizer =
        mock(com.qualityos.core.security.AccessAuthorizer.class);
    when(authorizer.requireAuthenticated(any()))
        .thenAnswer(
            invocation -> {
              Object current = invocation.getArgument(0);
              return current == null ? DelegationBootSupport.principal() : current;
            });
    when(authorizer.canViewSession(any(), any())).thenReturn(true);
    ObjectProvider<com.qualityos.core.delegation.WorkOrderStore> provider =
        mock(ObjectProvider.class);
    when(provider.getIfAvailable()).thenReturn(support.workOrders);
    return new AuditQueryApiController(support.sessionManager, authorizer, reader, provider);
  }

  private static WorkOrderRequest asyncRequest(String key) {
    return new WorkOrderRequest(
        key, CHILD, DelegationMode.ASYNC, "异步", "检索", Map.of(), Set.of("read_file"), 15_000L);
  }
}
