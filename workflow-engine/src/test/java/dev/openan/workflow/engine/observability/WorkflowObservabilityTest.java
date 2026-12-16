/*
 * Copyright (c) 2026 Huawei Technologies Co., Ltd.
 * All Rights Reserved.
 *
 * SPDX-License-Identifier: Apache-2.0
 *
 *    Licensed under the Apache License, Version 2.0 (the "License"); you may
 *    not use this file except in compliance with the License. You may obtain
 *    a copy of the License at
 *
 *         http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 *    WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 *    License for the specific language governing permissions and limitations
 *    under the License.
 */

package dev.openan.workflow.engine.observability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.openan.workflow.engine.model.Task;
import dev.openan.workflow.engine.model.Workflow;
import dev.openan.workflow.engine.model.WorkflowStep;
import io.opentelemetry.context.Scope;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import net.openan.observability.LogSeverity;
import net.openan.observability.Observability;
import net.openan.observability.ObservationSpan;
import net.openan.observability.SignalKind;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * The host-owned observability API must see one workflow span, one span per step, and the metric
 * pair that feeds the step dashboards. These tests drive the real emitter against mocked
 * Observability/ObservationSpan doubles, so no telemetry backend is involved.
 */
class WorkflowObservabilityTest {

  @Test
  void durationConvertsNanosecondsToFractionalSeconds() {
    assertEquals(1.25, WorkflowObservability.nanosToSeconds(1_250_000_000L));
    assertEquals(0.0005, WorkflowObservability.nanosToSeconds(500_000L));
  }

  @Test
  void terminalAutomationStateIsReportedOnWorkflowAndStepSignals() {
    Observability observe = mock(Observability.class);
    ObservationSpan workflowSpan = mock(ObservationSpan.class);
    ObservationSpan stepSpan = mock(ObservationSpan.class);
    when(observe.trace(eq("workflow"), eq(SignalKind.INTERNAL), anyMap())).thenReturn(workflowSpan);
    when(observe.trace(eq("step.diagnose"), eq(SignalKind.INTERNAL), anyMap(), eq(workflowSpan)))
        .thenReturn(stepSpan);
    var telemetry = new WorkflowObservability(observe, new Workflow(), "execution-test");
    var step = telemetry.startStep(WorkflowStep.builder().name("diagnose").build(), 0);
    telemetry.finishStep(step, true, null, false);
    telemetry.finishWorkflow(true, null, false);
    ArgumentCaptor<Map<String, Object>> stepAttrs = mapCaptor();
    verify(stepSpan).attributes(stepAttrs.capture());
    assertEquals(false, stepAttrs.getValue().get("workflow.step.automated"));
    ArgumentCaptor<Map<String, Object>> workflowAttrs = mapCaptor();
    verify(workflowSpan).attributes(workflowAttrs.capture());
    assertEquals(false, workflowAttrs.getValue().get("workflow.automated"));
    ArgumentCaptor<Map<String, Object>> metricAttrs = mapCaptor();
    verify(observe).metric(eq("workflow.count"), eq(1), metricAttrs.capture());
    assertEquals(false, metricAttrs.getValue().get("workflow.automated"));
  }

  @Test
  void workflowStartTracesTheWorkflowSpanWithThePsopIdentity() {
    Observability observe = mock(Observability.class);
    ObservationSpan span = mock(ObservationSpan.class);
    when(observe.trace(eq("workflow"), eq(SignalKind.INTERNAL), anyMap())).thenReturn(span);
    Workflow workflow =
        Workflow.builder()
            .id("psop-1")
            .name("spn-diagnosis")
            .steps(List.of(WorkflowStep.builder().name("diagnose").build()))
            .build();

    new WorkflowObservability(observe, workflow, "execution-1");

    ArgumentCaptor<Map<String, Object>> attributes = mapCaptor();
    verify(observe).trace(eq("workflow"), eq(SignalKind.INTERNAL), attributes.capture());
    // The span carries the psop identity. Assert the required entries rather than
    // whole-map equality: the SDK keeps adding attributes (workflow.name and
    // workflow.session_id arrived after this test was written), and an additive
    // change must not turn an identity contract into a failure.
    assertContainsAll(
        Map.of(
            "workflow.id", "psop-1",
            "workflow.type", "spn-diagnosis",
            "workflow.status", "running"),
        attributes.getValue());
    ArgumentCaptor<Map<String, Object>> logged = mapCaptor();
    verify(observe)
        .log(
            eq("workflow"),
            eq(LogSeverity.INFO),
            eq("workflow started"),
            logged.capture(),
            eq(span));
    assertEquals(attributes.getValue(), logged.getValue());
  }

  @Test
  void aWorkflowWithoutIdentityFallsBackToTheExecutionIdAndGenericType() {
    Observability observe = mock(Observability.class);
    ObservationSpan span = mock(ObservationSpan.class);
    when(observe.trace(eq("workflow"), eq(SignalKind.INTERNAL), anyMap())).thenReturn(span);

    new WorkflowObservability(observe, new Workflow(), "execution-42");

    ArgumentCaptor<Map<String, Object>> attributes = mapCaptor();
    verify(observe).trace(eq("workflow"), eq(SignalKind.INTERNAL), attributes.capture());
    assertEquals("execution-42", attributes.getValue().get("workflow.id"));
    assertEquals("workflow", attributes.getValue().get("workflow.type"));
  }

  @Test
  void startStepTracesTheStepUnderTheWorkflowSpanWithItsOwnerAgent() {
    Observability observe = mock(Observability.class);
    ObservationSpan workflowSpan = mock(ObservationSpan.class);
    ObservationSpan stepSpan = mock(ObservationSpan.class);
    when(observe.trace(eq("workflow"), eq(SignalKind.INTERNAL), anyMap())).thenReturn(workflowSpan);
    when(observe.trace(eq("step.diagnose"), eq(SignalKind.INTERNAL), anyMap(), eq(workflowSpan)))
        .thenReturn(stepSpan);
    var observability = new WorkflowObservability(observe, new Workflow(), "execution-1");
    WorkflowStep step =
        WorkflowStep.builder()
            .name("diagnose")
            .subtasks(
                List.of(Task.builder().agent("City1 Agent").skill("s").description("d").build()))
            .build();

    WorkflowObservability.StepObservation started = observability.startStep(step, 2);

    ArgumentCaptor<Map<String, Object>> attributes = mapCaptor();
    verify(observe)
        .trace(
            eq("step.diagnose"), eq(SignalKind.INTERNAL), attributes.capture(), eq(workflowSpan));
    assertContainsAll(
        Map.of(
            "workflow.step.name", "diagnose",
            "workflow.step.id", "diagnose",
            "workflow.step.status", "running",
            "workflow.step.owner_agent", "City1 Agent"),
        attributes.getValue());
    verify(observe)
        .log(
            eq("step"),
            eq(LogSeverity.INFO),
            eq("step started"),
            eq(attributes.getValue()),
            eq(stepSpan));
  }

  @Test
  void aStepWithoutSubtasksIsOwnedByTheWorkflowEngine() {
    Observability observe = mock(Observability.class);
    when(observe.trace(any(), any(), anyMap(), any())).thenReturn(mock(ObservationSpan.class));
    var observability = new WorkflowObservability(observe, new Workflow(), "execution-1");
    WorkflowStep step = WorkflowStep.builder().name("solo").build();

    observability.startStep(step, 0);

    ArgumentCaptor<Map<String, Object>> attributes = mapCaptor();
    verify(observe).trace(eq("step.solo"), eq(SignalKind.INTERNAL), attributes.capture(), any());
    assertEquals("workflow-engine", attributes.getValue().get("workflow.step.owner_agent"));
  }

  @Test
  void aSubtaskWithoutAnAgentIsOwnedByTheWorkflowEngine() {
    Observability observe = mock(Observability.class);
    when(observe.trace(any(), any(), anyMap(), any())).thenReturn(mock(ObservationSpan.class));
    var observability = new WorkflowObservability(observe, new Workflow(), "execution-1");
    WorkflowStep step =
        WorkflowStep.builder()
            .name("unnamed-owner")
            .subtasks(List.of(Task.builder().skill("s").description("d").build()))
            .build();

    observability.startStep(step, 0);

    ArgumentCaptor<Map<String, Object>> attributes = mapCaptor();
    verify(observe)
        .trace(eq("step.unnamed-owner"), eq(SignalKind.INTERNAL), attributes.capture(), any());
    assertEquals("workflow-engine", attributes.getValue().get("workflow.step.owner_agent"));
  }

  @Test
  void finishStepSuccessMarksTheSpanOkAndReportsTheStepMetrics() {
    Observability observe = mock(Observability.class);
    ObservationSpan stepSpan = mock(ObservationSpan.class);
    when(observe.trace(any(), any(), anyMap(), any())).thenReturn(stepSpan);
    var observability = new WorkflowObservability(observe, new Workflow(), "execution-1");
    WorkflowStep step =
        WorkflowStep.builder()
            .name("diagnose")
            .subtasks(
                List.of(Task.builder().agent("City1 Agent").skill("s").description("d").build()))
            .build();
    WorkflowObservability.StepObservation started = observability.startStep(step, 0);

    observability.finishStep(started, true, null);

    ArgumentCaptor<Map<String, Object>> attributes = mapCaptor();
    verify(stepSpan).attributes(attributes.capture());
    assertEquals("completed", attributes.getValue().get("workflow.step.status"));
    verify(stepSpan).ok();
    verify(observe)
        .log(
            eq("step"),
            eq(LogSeverity.INFO),
            eq("step completed"),
            eq(attributes.getValue()),
            eq(stepSpan));
    ArgumentCaptor<Map<String, Object>> metricAttributes = mapCaptor();
    verify(observe).metric(eq("step.duration"), anyDouble(), metricAttributes.capture());
    verify(observe).metric(eq("step.count"), eq(1), metricAttributes.capture());
    assertContainsAll(
        Map.of("workflow.step.status", "success", "gen_ai.agent.name", "City1 Agent"),
        metricAttributes.getValue());
    verify(stepSpan).close();
  }

  @Test
  void finishStepFailureMarksTheSpanErroredWithoutAThrowable() {
    Observability observe = mock(Observability.class);
    ObservationSpan stepSpan = mock(ObservationSpan.class);
    when(observe.trace(any(), any(), anyMap(), any())).thenReturn(stepSpan);
    var observability = new WorkflowObservability(observe, new Workflow(), "execution-1");
    WorkflowStep step = WorkflowStep.builder().name("merge").build();
    WorkflowObservability.StepObservation started = observability.startStep(step, 0);

    observability.finishStep(started, false, null);

    verify(stepSpan).error();
    verify(observe)
        .log(eq("step"), eq(LogSeverity.ERROR), eq("step failed"), anyMap(), eq(stepSpan));
    ArgumentCaptor<Map<String, Object>> metricAttributes = mapCaptor();
    verify(observe).metric(eq("step.count"), eq(1), metricAttributes.capture());
    assertEquals(
        Map.of("workflow.step.status", "failed", "gen_ai.agent.name", "workflow-engine"),
        metricAttributes.getValue());
  }

  @Test
  void finishStepCarriesTheThrownErrorOntoTheSpan() {
    Observability observe = mock(Observability.class);
    ObservationSpan stepSpan = mock(ObservationSpan.class);
    when(observe.trace(any(), any(), anyMap(), any())).thenReturn(stepSpan);
    var observability = new WorkflowObservability(observe, new Workflow(), "execution-1");
    WorkflowStep step = WorkflowStep.builder().name("diagnose").build();
    WorkflowObservability.StepObservation started = observability.startStep(step, 0);
    var failure = new IllegalStateException("agent refused");

    observability.finishStep(started, false, failure);

    verify(stepSpan).error(failure);
    verify(stepSpan).close();
  }

  @Test
  void withStepContextRunsTheActionInsideTheStepSpanScope() {
    Observability observe = mock(Observability.class);
    ObservationSpan stepSpan = mock(ObservationSpan.class);
    Scope scope = mock(Scope.class);
    when(observe.trace(any(), any(), anyMap(), any())).thenReturn(stepSpan);
    when(stepSpan.makeCurrent()).thenReturn(scope);
    var observability = new WorkflowObservability(observe, new Workflow(), "execution-1");
    WorkflowStep step = WorkflowStep.builder().name("diagnose").build();
    WorkflowObservability.StepObservation started = observability.startStep(step, 0);

    String result = observability.withStepContext(started, () -> "produced");

    assertEquals("produced", result);
    verify(scope).close();
  }

  @Test
  void withStepContextOfARunnableRunsInsideTheScope() {
    Observability observe = mock(Observability.class);
    ObservationSpan stepSpan = mock(ObservationSpan.class);
    Scope scope = mock(Scope.class);
    when(observe.trace(any(), any(), anyMap(), any())).thenReturn(stepSpan);
    when(stepSpan.makeCurrent()).thenReturn(scope);
    var observability = new WorkflowObservability(observe, new Workflow(), "execution-1");
    WorkflowStep step = WorkflowStep.builder().name("diagnose").build();
    WorkflowObservability.StepObservation started = observability.startStep(step, 0);
    var ran = new AtomicBoolean();

    observability.withStepContext(started, () -> ran.set(true));

    assertTrue(ran.get());
    verify(scope).close();
  }

  @Test
  void withStepContextWithoutAStepRunsTheActionBare() {
    Observability observe = mock(Observability.class);
    var observability = new WorkflowObservability(observe, new Workflow(), "execution-1");
    var ran = new AtomicBoolean();

    assertEquals("bare", observability.withStepContext(null, () -> "bare"));
    observability.withStepContext(null, () -> ran.set(true));

    assertTrue(ran.get());
  }

  @Test
  void withStepContextRejectsANullAction() {
    Observability observe = mock(Observability.class);
    var observability = new WorkflowObservability(observe, new Workflow(), "execution-1");

    var failure =
        assertThrows(
            NullPointerException.class,
            () -> observability.withStepContext(null, (Supplier<Object>) null));
    assertEquals("action", failure.getMessage());
  }

  @Test
  void finishWorkflowSuccessClosesTheWorkflowSpanAndReportsTheWorkflowMetrics() {
    Observability observe = mock(Observability.class);
    ObservationSpan workflowSpan = mock(ObservationSpan.class);
    when(observe.trace(eq("workflow"), eq(SignalKind.INTERNAL), anyMap())).thenReturn(workflowSpan);
    var observability =
        new WorkflowObservability(
            observe, Workflow.builder().id("psop-1").name("spn-diagnosis").build(), "execution-1");

    observability.finishWorkflow(true, null);

    ArgumentCaptor<Map<String, Object>> attributes = mapCaptor();
    verify(workflowSpan).attributes(attributes.capture());
    assertEquals("completed", attributes.getValue().get("workflow.status"));
    verify(workflowSpan).ok();
    verify(observe)
        .log(
            eq("workflow"),
            eq(LogSeverity.INFO),
            eq("workflow completed"),
            eq(attributes.getValue()),
            eq(workflowSpan));
    ArgumentCaptor<Map<String, Object>> metric = mapCaptor();
    verify(observe).metric(eq("workflow.duration"), anyDouble(), metric.capture());
    verify(observe).metric(eq("workflow.count"), eq(1), metric.capture());
    assertEquals(
        Map.of("workflow.type", "spn-diagnosis", "workflow.status", "completed"),
        metric.getValue());
    verify(workflowSpan).close();
  }

  @Test
  void finishWorkflowFailureReportsTheErrorAndTheFailedStatus() {
    Observability observe = mock(Observability.class);
    ObservationSpan workflowSpan = mock(ObservationSpan.class);
    when(observe.trace(eq("workflow"), eq(SignalKind.INTERNAL), anyMap())).thenReturn(workflowSpan);
    var observability = new WorkflowObservability(observe, new Workflow(), "execution-1");
    var failure = new IllegalStateException("center unreachable");

    observability.finishWorkflow(false, failure);

    verify(workflowSpan).error(failure);
    verify(observe)
        .log(
            eq("workflow"),
            eq(LogSeverity.ERROR),
            eq("workflow failed"),
            anyMap(),
            eq(workflowSpan));
    ArgumentCaptor<Map<String, Object>> metric = mapCaptor();
    verify(observe).metric(eq("workflow.count"), eq(1), metric.capture());
    assertEquals(
        Map.of("workflow.type", "workflow", "workflow.status", "failed"), metric.getValue());
    verify(workflowSpan).close();
  }

  @Test
  void finishWorkflowWithoutAnErrorButFailedMarksTheSpanErrored() {
    Observability observe = mock(Observability.class);
    ObservationSpan workflowSpan = mock(ObservationSpan.class);
    when(observe.trace(eq("workflow"), eq(SignalKind.INTERNAL), anyMap())).thenReturn(workflowSpan);
    var observability = new WorkflowObservability(observe, new Workflow(), "execution-1");

    observability.finishWorkflow(false, null);

    verify(workflowSpan).error();
    verify(workflowSpan).close();
  }

  @SuppressWarnings("unchecked")
  private static ArgumentCaptor<Map<String, Object>> mapCaptor() {
    return ArgumentCaptor.forClass((Class<Map<String, Object>>) (Class<?>) Map.class);
  }

  /**
   * Asserts that every expected attribute is present with the expected value.
   *
   * <p>Attributes are additive by contract: the SDK keeps enriching spans (workflow.name and
   * workflow.session_id were added on top of the identity fields), so tests pin the entries they
   * depend on instead of the exact map.
   */
  private static void assertContainsAll(Map<String, Object> expected, Map<String, Object> actual) {
    Map<String, Object> mismatched = new LinkedHashMap<>();
    expected.forEach(
        (key, value) -> {
          if (!Objects.equals(actual.get(key), value)) {
            mismatched.put(key, actual.get(key));
          }
        });
    assertTrue(
        mismatched.isEmpty(),
        () ->
            "expected the attributes to contain "
                + expected
                + " but these entries differ: "
                + mismatched
                + " (actual span attributes: "
                + actual
                + ")");
  }
}
