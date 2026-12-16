/*
 * Copyright (c) 2026 Huawei Technologies Co., Ltd.
 * All Rights Reserved.
 *
 * SPDX-License-Identifier: Apache-2.0
 *
 *    Licensed under the Apache License, Version 2.0 (the License); you may
 *    not use this file except in compliance with the License. You may obtain
 *    a copy of the License at
 *
 *         http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an AS IS BASIS, WITHOUT
 *    WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 *    License for the specific language governing permissions and limitations
 *    under the License.
 */

package dev.openan.workflow.engine.observability;

import dev.openan.workflow.engine.model.Workflow;
import dev.openan.workflow.engine.model.WorkflowStep;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import net.openan.observability.LogSeverity;
import net.openan.observability.Observability;
import net.openan.observability.ObservationSpan;
import net.openan.observability.SignalKind;

/** Emits workflow and step signals through a host-provided Observability SDK API. */
public final class WorkflowObservability {
  private final Observability observe;
  private final String workflowId;
  private final String workflowName;
  private final String workflowType;
  private final String workflowSessionId;
  private final long workflowStartedNanos;
  private final ObservationSpan workflowSpan;

  public WorkflowObservability(Observability observe, Workflow workflow, String executionId) {
    this.observe = observe;
    this.workflowId = valueOr(workflow.getId(), executionId);
    this.workflowName = valueOr(workflow.getName(), "workflow");
    this.workflowType = workflowName;
    this.workflowSessionId = executionId;
    this.workflowStartedNanos = System.nanoTime();
    this.workflowSpan =
        observe.trace("workflow", SignalKind.INTERNAL, workflowAttributes("running"));
    observe.log(
        "workflow",
        LogSeverity.INFO,
        "workflow started",
        workflowLogAttributes("running"),
        workflowSpan);
  }

  public StepObservation startStep(WorkflowStep step, int index) {
    String name = valueOr(step.getName(), "unnamed");
    String ownerAgent = ownerAgent(step);
    Map<String, Object> attributes = stepAttributes(name, index, ownerAgent, "running");
    ObservationSpan span =
        observe.trace("step." + name, SignalKind.INTERNAL, attributes, workflowSpan);
    observe.log("step", LogSeverity.INFO, "step started", attributes, span);
    return new StepObservation(name, index, ownerAgent, System.nanoTime(), span);
  }

  public void finishStep(StepObservation step, boolean success, Throwable error) {
    finishStep(step, success, error, null);
  }

  public void finishStep(
      StepObservation step, boolean success, Throwable error, Boolean automated) {
    String status = success ? "completed" : "failed";
    Map<String, Object> attributes = stepAttributes(step.name, step.index, step.ownerAgent, status);
    if (automated != null) attributes.put("workflow.step.automated", automated);
    step.span.attributes(attributes);
    if (error == null && success) step.span.ok();
    else if (error != null) step.span.error(error);
    else step.span.error();
    observe.log(
        "step",
        success ? LogSeverity.INFO : LogSeverity.ERROR,
        success ? "step completed" : "step failed",
        attributes,
        step.span);
    Map<String, Object> metricAttributes =
        Map.of(
            "workflow.step.status",
            success ? "success" : "failed",
            "gen_ai.agent.name",
            step.ownerAgent);
    observe.metric("step.duration", elapsedSeconds(step.startedNanos), metricAttributes);
    observe.metric("step.count", 1, metricAttributes);
    step.span.close();
  }

  /** Runs asynchronous step work with the step span restored as the current context. */
  public <T> T withStepContext(StepObservation step, Supplier<T> action) {
    Objects.requireNonNull(action, "action");
    if (step == null) return action.get();
    try (var scope = step.span.makeCurrent()) {
      return action.get();
    }
  }

  /** Runs asynchronous step work with the step span restored as the current context. */
  public void withStepContext(StepObservation step, Runnable action) {
    withStepContext(
        step,
        () -> {
          action.run();
          return null;
        });
  }

  public void finishWorkflow(boolean success, Throwable error) {
    finishWorkflow(success, error, null);
  }

  public void finishWorkflow(boolean success, Throwable error, Boolean automated) {
    String status = success ? "completed" : "failed";
    Map<String, Object> attributes = workflowAttributes(status);
    if (automated != null) attributes.put("workflow.automated", automated);
    workflowSpan.attributes(attributes);
    if (error == null && success) workflowSpan.ok();
    else if (error != null) workflowSpan.error(error);
    else workflowSpan.error();
    observe.log(
        "workflow",
        success ? LogSeverity.INFO : LogSeverity.ERROR,
        success ? "workflow completed" : "workflow failed",
        workflowFinishedLogAttributes(status, automated),
        workflowSpan);
    Map<String, Object> metric = new LinkedHashMap<>();
    metric.put("workflow.type", workflowType);
    metric.put("workflow.status", status);
    if (automated != null) metric.put("workflow.automated", automated);
    observe.metric("workflow.duration", elapsedSeconds(workflowStartedNanos), metric);
    observe.metric("workflow.count", 1, metric);
    workflowSpan.close();
  }

  private Map<String, Object> workflowAttributes(String status) {
    Map<String, Object> attributes = new LinkedHashMap<>();
    attributes.put("workflow.id", workflowId);
    attributes.put("workflow.name", workflowName);
    attributes.put("workflow.type", workflowType);
    attributes.put("workflow.session_id", workflowSessionId);
    attributes.put("workflow.status", status);
    return attributes;
  }

  private Map<String, Object> workflowLogAttributes(String status) {
    Map<String, Object> attributes = workflowAttributes(status);
    addBusinessValue(
        attributes, "business.domain", System.getProperty("openan.workflow.business.domain"));
    addBusinessValue(
        attributes, "business.customer", System.getProperty("openan.workflow.business.customer"));
    return attributes;
  }

  private Map<String, Object> workflowFinishedLogAttributes(String status, Boolean automated) {
    Map<String, Object> attributes = workflowLogAttributes(status);
    if (automated != null) attributes.put("workflow.automated", automated);
    return attributes;
  }

  private static void addBusinessValue(Map<String, Object> attributes, String key, String value) {
    if (value != null && !value.isBlank()) {
      attributes.put(key, value);
    }
  }

  private static Map<String, Object> stepAttributes(
      String name, int index, String ownerAgent, String status) {
    Map<String, Object> attributes = new LinkedHashMap<>();
    attributes.put("workflow.step.name", name);
    // PSOP steps have a unique name but no separate ID field.
    attributes.put("workflow.step.id", name);
    attributes.put("workflow.step.status", status);
    attributes.put("workflow.step.owner_agent", ownerAgent);
    return attributes;
  }

  private static String ownerAgent(WorkflowStep step) {
    if (step.getSubtasks() == null || step.getSubtasks().isEmpty()) return "workflow-engine";
    return valueOr(step.getSubtasks().get(0).getAgent(), "workflow-engine");
  }

  private static String valueOr(String value, String fallback) {
    return value == null || value.isBlank() ? fallback : value;
  }

  private static double elapsedSeconds(long startedNanos) {
    return nanosToSeconds(System.nanoTime() - startedNanos);
  }

  static double nanosToSeconds(long nanos) {
    return nanos / 1_000_000_000.0;
  }

  /** A step span and its timing state. */
  public static final class StepObservation {
    public String name() {
      return name;
    }

    private final String name;
    private final int index;
    private final String ownerAgent;
    private final long startedNanos;
    private final ObservationSpan span;

    private StepObservation(
        String name, int index, String ownerAgent, long startedNanos, ObservationSpan span) {
      this.name = name;
      this.index = index;
      this.ownerAgent = ownerAgent;
      this.startedNanos = startedNanos;
      this.span = span;
    }
  }
}
