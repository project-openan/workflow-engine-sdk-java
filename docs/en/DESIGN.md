# A2A-T Engine SDK - Design

> Architecture and design rationale for the A2A-T Workflow Execution Engine.
> This document describes the system as implemented by current source (see CHANGELOG for release boundaries). It is written for
> engineers integrating or extending the SDK, not as a walkthrough of any
> particular bug-fix history.

---

## 1. Overview

The SDK is an embedded workflow protocol scheduler, not a separately deployed business service. The host supplies final
content; the engine owns DAG execution, parallel scheduling, A2A envelopes, authentication, transport, waiting and
result association. Host callbacks choose whether/how to invoke A2A-T natural-language or structured content APIs.
Templates, schemas, LLMs and semantic validation belong to the host. The engine uses a2a-t-core only for canonical
negotiation context and metadata copying, not content generation.

| Engine responsibility                                           | Host responsibility                                           |
|-----------------------------------------------------------------|---------------------------------------------------------------|
| DAG, task/context association, concurrency and route validation | Final content, routing policy and local analysis              |
| Select complete upstream results with contextFrom               | Consume evidence and map downstream business input            |
| A2A authentication and transport mechanics                      | Credential source, AuthProvider and deployment                |
| Independent sends, subscription handles and lifecycle           | Authorization policy, subscription content and closure timing |

## 2. Host Integration and Surrounding Systems

```mermaid
%%{
  init: {
    "flowchart": {
      "curve": "basis",
      "nodeSpacing": 55,
      "rankSpacing": 75
    }
  }
}%%
flowchart TB
    classDef external fill: #EEF4FF, stroke: #2563EB, color: #172554, stroke-width: 1.5px
    classDef host fill: #FFF7ED, stroke: #EA580C, color: #431407, stroke-width: 1.5px
    classDef sdk fill: #ECFDF5, stroke: #059669, color: #052E16, stroke-width: 1.5px
    classDef local fill: #F8FAFC, stroke: #64748B, color: #0F172A, stroke-dasharray: 5 3
    classDef agent fill: #F5F3FF, stroke: #7C3AED, color: #2E1065, stroke-width: 1.5px

    subgraph CONTROL["External systems"]
        direction LR
        CALLER["External A2A requester<br/>Task request and final response"]:::external
        REG["Registry center<br/>AgentCard publication and discovery"]:::external
        ORCH["Orchestration center<br/>Workflow search/loading and execution-event ingestion"]:::external
        OBSEXT["Observability backend<br/>OTLP traces, metrics and logs"]:::external
    end

    subgraph HOST["Host agent"]
        direction TB
        ENTRY["A2A server entry<br/>Receive and validate inbound tasks"]:::host
        ADAPTER["Host integration layer<br/>Prepare AgentCards, Workflow, configuration and context"]:::host

        subgraph ENGINE["Embedded Workflow Execution Engine SDK"]
            direction TB
            LOAD["Discovery and registration helpers<br/>RegistryClient / LoadPsop"]:::sdk
            RUN["Workflow protocol scheduling<br/>ExecutePsop → WorkflowExecutor<br/>Task-T + Negotiation-T"]:::sdk
            CALLBACK["Host callbacks<br/>ControlPoint / EventCallback / onFinish"]:::sdk
            EXT["Independent protocol operations<br/>ExtensionSender<br/>Authorization-T / Notification-T"]:::sdk
            REPORT["Execution reporting<br/>CenterExecutionReporting → ExecutionReporter<br/>durable spool · CloudEvents"]:::sdk
            OBSV["Workflow observability<br/>WorkflowObservability<br/>spans · metrics · logs"]:::sdk
        end

        BIZ["Host business implementation<br/>Content, routing, aggregation, persistence and notification handling"]:::host
    end

    subgraph SAMPLE["Optional local test resources (non-production)"]
        direction LR
        LOCALCARD["Local AgentCard JSON"]:::local
        LOCALPSOP["Sample Workflow (built in code)"]:::local
    end

    subgraph DOWNSTREAM["Dispatched agents"]
        AGENTS["One or more dispatched agents"]:::agent
    end

    CALLER <-->|"A2A request / final result"| ENTRY
    ENTRY -->|"Validated intent and input"| ADAPTER
    REG -->|"Discover AgentCards"| LOAD
    ORCH -->|"Search / load Workflow"| LOAD
    LOCALCARD -.->|"Development fixture"| ADAPTER
    LOCALPSOP -.->|"Development fixture"| ADAPTER
    LOAD -->|"Discovery results"| ADAPTER
    ADAPTER -->|" Workflow + AgentCards "| RUN
    RUN <-->|"Business decisions and results"| CALLBACK
    CALLBACK <-->|"Callbacks"| BIZ
    ADAPTER -->|"Independent business timing"| EXT
    RUN <-->|"Task-T; Negotiation-T when required"| AGENTS
    EXT <-->|"Authorization-T / Notification-T"| AGENTS
    RUN -->|"run events (best effort)"| REPORT
    REPORT -->|"POST /api/v1/execution-events"| ORCH
    ADAPTER -->|"host Observability"| OBSV
    RUN -->|"workflow and step signals"| OBSV
    OBSV -->|"OTLP"| OBSEXT
    BIZ -->|"Final business result"| ENTRY
```

The SDK in this diagram is a library embedded in the host-agent process, not a separately deployed orchestration
service:

1. The host agent receives and validates an inbound A2A task, then prepares the execution intent and business input.
2. The host agent obtains dispatched-agent cards from a registry and loads a `Workflow` from an orchestration center.
   `RegistryClient` (AgentCard discovery and registration) and `LoadPsop` are optional helpers; discovery/registration
   timing, caching, and failure policy remain host-agent responsibilities.
3. The host agent passes the `Workflow`, AgentCards, runtime intent, and callbacks to `ExecutePsop`. The engine walks the
   DAG, dispatches ready tasks concurrently, and handles Negotiation-T when required. `ControlPoint` returns business
   content, local results, routing decisions, and negotiation replies.
4. The host agent consumes `ExecutionResult` and returns or persists the final business result.
5. Authorization-T and Notification-T are invoked by the host agent at independent business times through
   `ExtensionSender`. They are outside the DAG and do not share a transport, runtime, or context with workflow tasks.

Local AgentCard files and the code-built sample workflow are development fixtures, not production discovery or
disaster-recovery rules. The
editable diagram source is
[`docs/diagrams/workflow-engine-surrounding-systems.mmd`](../diagrams/workflow-engine-surrounding-systems.mmd).

---

## 3. Layered Architecture

The SDK is structured in four layers. Each layer builds on the one below; each has a single responsibility and a clear
entry point.

```mermaid
graph TD
    L2["Layer 2 - Orchestration<br/>ExecutePsop<br/>lifecycle, event stream, cancellation, onFinish persistence"]
    L1["Layer 1 - Traversal<br/>WorkflowExecutor<br/>DAG walk, parallel dispatch, context assembly, routing"]
    L0["Layer 0 - Communication<br/>A2ATransport + two facades<br/>WorkflowEngineClient (workflow / standalone tasks) | ExtensionSender (independent operations)"]
    F["Foundation - Decision<br/>ControlPoint<br/>user-implemented business decisions"]

    L2 --> L1 --> L0
    L0 -.-> F
```

The layer view expands into the software module view (the engine in relation to the host agent, the orchestration center, the registry center, the dispatched agents, and the two SDK layers):

```mermaid
flowchart TB
    subgraph HOST["Host Agent (business application)"]
        direction LR
        WB["Northbound task intake · workflow selection"]
        BIZ["Business callbacks<br/>onTask / onSelfTask / onRoute / onNegotiation"]
        GEN["Content generation and validation<br/>(a2a-t-client)"]
    end

    subgraph ENGINE["Workflow Execution Engine (Maven dependency, embedded in the host process)"]
        subgraph KERNEL["Scheduling kernel (zero A2A-T dependency, guarded by an architecture test)"]
            direction LR
            EXE["WorkflowExecutor<br/>DAG validation · parallel dispatch · aggregation"]
            CTXB["ContextBuilder<br/>upstream window selection"]
            CP["ControlPoint callback contract<br/>EventCallback event outlet"]
            MODEL["model<br/>workflow definitions · message carriers"]
        end
        subgraph ADAPTER["Protocol adaptation layer"]
            direction LR
            WEC["DefaultWorkflowEngineClient<br/>task dispatch · negotiation correlation and reply validation"]
            EXT["DefaultExtensionSender<br/>authorization / subscription (independent channels)"]
            TRANS["A2ATransport base<br/>A2A runtime · authentication · SSE extraction · standard error-envelope detection"]
            OBSV["WireLog · ProtocolLogger<br/>wire-level observation"]
            REGC["LoadPsop · RegistryClient<br/>orchestration / registry clients"]
            MSG["Thin conversion helpers (A2atMessages and peers)"]
        end
    end

    subgraph SDK["Protocol SDK layer"]
        direction LR
        A2AJ["a2a-java-sdk<br/>REST / JSON-RPC / gRPC transports · A2A types"]
        A2ATC["a2a-t-sdk (a2a-t-core)<br/>telecom extension URIs · negotiation context"]
    end

    subgraph SYS["External systems"]
        direction LR
        ORCH["Orchestration center<br/>workflow definitions (PSOP)"]
        REGT["Registry center<br/>AgentCards"]
        DISPATCHED["Dispatched agents"]
    end

    WB ==>|"selects workflow and starts"| EXE
    BIZ -.->|"implements"| CP
    EXE -->|"invokes business during scheduling"| CP
    EXE --- MODEL
    CP --- MODEL
    EXE --> CTXB
    EXE -->|"task dispatch"| WEC
    WEC --> TRANS
    EXT --> TRANS
    TRANS --> OBSV
    TRANS --> A2AJ
    MSG -.->|"only reference site inside the engine"| A2ATC
    A2AJ -->|"Task-T · Negotiation-T<br/>Authorization-T · Notification-T"| DISPATCHED
    REGC -->|"workflow search"| ORCH
    REGC -->|"AgentCard retrieval"| REGT
```

Key properties of the module view: the engine is embedded in the host process as a Maven dependency, started
by host code and extended through the callbacks. The scheduling kernel (core/control/model packages)
references no A2A-T SDK types — a boundary guarded by the `ContentDependencyBoundaryTest` architecture test.
The client protocol adaptation layer (A2ATExtension, A2atMessages, DefaultWorkflowEngineClient) is the only
place inside the engine that references a2a-t-sdk. All four interaction types with dispatched agents —
Task-T, Negotiation-T, Authorization-T, Notification-T — travel over a2a-java-sdk transports, with
authorization and subscription on channels independent of the workflow. The orchestration and registry
centers are reached only by the engine clients for workflow-definition search/load, execution-event reporting
and AgentCard retrieval; the selection strategy itself belongs to the host. A call rejected before task creation with a non-2xx
response and the standard A2A error envelope is detected by the transport layer and projected to a
stable error code (`a2a.<reason>`); it enters no negotiation and is not retried automatically. A
business failure after task creation is still reported as HTTP 200 with `TASK_STATE_FAILED`
carrying the failure evidence. Once a task is dispatched, a result that completes after the
callback budget expires or the run is cancelled is ignored and never sent to the remote agent.

Execution reporting (`ExecutionReporter`, `CenterExecutionReporting`) and workflow observability (`WorkflowObservability`)
are outside this scheduling/protocol view; see [§3.5](#35-execution-reporting-and-observability) and the surrounding-systems
diagram above.

### 3.1 Layer 0 - Communication

A2ATransport uses A2A SDK REST, JSON-RPC and gRPC bindings for authentication, delivery and complete response assembly.
WorkflowEngineClient accepts MessageContent for workflow or standalone tasks and manages task association, waiting,
negotiation continuation and non-final task cleanup. ExtensionSender
provides independent sendAuthorization and openNotification operations. The implementations are reusable; task,
authorization and notification do not share transport/runtime/context instances. ProtocolResponses assembles artifact
deltas by identity and ReceivedMessage preserves metadata at each level.

### 3.2 Layer 1 - Traversal

**`WorkflowExecutor`** walks the DAG. At each step it selects typed upstream results according to `contextFrom`
(`ContextBuilder`), dispatches subtasks concurrently, applies the step's success policy, and determines the next step
(s). It delegates every *decision* to
`ControlPoint` and every *send* to `WorkflowEngineClient`.

TaskRequest separates current input from workflowInput. ContextBuilder selects complete upstream views and convenience
outputs; it never formats or generates downstream content. The host decides how to consume them.

Step dispatch rules:

- Steps whose predecessors are all satisfied are collected and dispatched in parallel (`CompletableFuture`), so steps at
  the same layer run concurrently.
- Subtasks within a step also run in parallel.
- `ALL_SUCCESS` - all subtasks must succeed.
- `ANY_SUCCESS` - the first successful subtask wins; the rest are cancelled.
- `SELF_LOOP` - the task is handled locally via `onSelfTask`, with no A2A-T message sent to the agent.

### 3.3 Layer 2 - Orchestration

**`ExecutePsop`** is the high-level runner. It wraps the executor with a lifecycle (start / complete / error / close),
event serialization, client-disconnect cancellation, and an
`onFinish` persistence hook. Most integrations use this layer.

### 3.4 spring-boot-starter Server Auto-Configuration

The repository is a multi-module Maven build with `workflow-engine`, `spring-boot-starter`, and `samples`. The
`spring-boot-starter` module targets the A2A **server side** (dispatched agents) and is independent of the
client/workflow-side engine above; it is not part of the layer architecture. It additionally carries the
client/workflow-side observability auto-configuration (`a2at.observability`), which starts the host's
`ObservabilitySdk` and exposes `WorkflowExecutionFactory`; the server and workflow halves register disjoint beans.

In a Spring Boot web application, `A2AAutoConfiguration` registers the A2A SDK server components (task store, event
bus, request/REST handlers, all `@ConditionalOnMissingBean`) as Spring beans when `@ConditionalOnWebApplication`,
`@ConditionalOnClass(AgentExecutor)` and `a2at.server.enabled=true` hold. `A2AController` exposes `message:send`,
`message:stream` and task query/cancel/subscribe endpoints; `A2ASlashActionAliasController` serves slash-style action
aliases for gateways that reject colon paths. Configuration is carried by `A2AProperties` (prefix `a2at.server`).
`WorkflowObservabilityAutoConfiguration` and `WorkflowObservabilityProperties` (prefix `a2at.observability`) provide
observability-reporting auto-configuration. See the [API reference](API_REFERENCE.md) for the property table and bean list.

### 3.5 Execution reporting and observability

Execution reporting is a separate, fail-open path beside the scheduling kernel. `ExecutePsop` reaches a reporter through
an `ObservationSink` seam and guards every call, so a reporting failure can lose only a report and never the result or
the host-visible event stream. `CenterExecutionReporting` reuses the orchestration-center connection and creates one
`ExecutionReporter` for the first PSOP whose published revision carries a reporting identity
(`execution_reporting_source`). The reporter writes ordered CloudEvents to a durable per-host spool
(`~/.openan/execution-events` by default), sends batches to `POST /api/v1/execution-events`, and removes them only after
the center acknowledges them; unresolved conflicts and `EXECUTION_CLOSED` set a run aside as rejected instead of
retrying forever. `ContentCapture` owns the disclosure policy: automatic reporting keeps readable summaries and no
structured outputs, while an explicit whitelist or `ContentCapture.all()` opts into structured replay. A reporting
batch retries once after a 401; business writes are never replayed.

Workflow observability is host-owned too: the host starts and closes `ObservabilitySdk` (or enables the starter
auto-configuration below) and supplies `sdk.observe()` through `ExecutePsop.Builder.observability(...)` or
`WorkflowExecutionFactory`. `WorkflowObservability` turns each run
into `workflow` and `step.<name>` spans plus `workflow.duration`/`step.duration` (seconds), `workflow.count`/`step.count`
and lifecycle logs, and propagates step trace context. Terminal automation state from
`ControlPoint.workflowAutomated`/`stepAutomated` is sent as `workflow.automated`/`workflow.step.automated` only when the
Observability SDK release defines those attributes; this release pins `observability-sdk:1.0.0`, while older `0.0.1-rc.1` does not. The
spring-boot-starter can auto-configure the SDK, the `Observability` bean and `WorkflowExecutionFactory` when
`a2at.observability.enabled=true`.

---

## 4. Decision Interfaces

```java
interface ControlPoint {
    static Builder builder();

    CompletableFuture<MessageContent> onTask(TaskRequest request);
    CompletableFuture<TaskResult> onSelfTask(TaskRequest request);
    CompletableFuture<RouteDecision> onRoute(RouteRequest request);
    CompletableFuture<NegotiationReply> onNegotiation(NegotiationRequest request);

    // Optional terminal automation-state hooks; return Optional.empty() when unknown
    default Optional<Boolean> workflowAutomated(boolean success) { return Optional.empty(); }
    default Optional<Boolean> stepAutomated(String stepName, boolean success) { return Optional.empty(); }
}
```

onTask returns final parts/metadata/extensions; the engine sends them without generating or rewriting content.
onSelfTask returns local TaskResult, onRoute independently allows or denies one conditional edge, and onNegotiation
returns Send or Stop. Unconditional edges bypass onRoute and always run. Unimplemented callbacks fail explicitly. No
echo-success, implicit route approval or automatic consent.
`workflowAutomated`/`stepAutomated` flag the terminal automation state of a workflow or step for observability
reporting; hosts without that information return the default `Optional.empty()`.
See [Business callback contract](BUSINESS_CALLBACKS.md) for fields and working examples.

## 5. A2A-T Extension Model

Task-T: the host generates final content; the engine envelopes and sends it. AgentCard declarations do not trigger
generation.

Negotiation-T:

The host business decides whether a task allows negotiation through the initial `MessageContent.extensions`. Neither
the AgentCard declaration nor the callback itself activates it. The engine only maps that selection to the message and
the `A2A-Extensions` request header, then manages subsequent negotiation correlation.

Only a remote `INPUT_REQUIRED` or a taskless bare message carrying a valid Negotiation-T Propose enters
`onNegotiation` (the latter is the A2A-T pre-task mode: correlated by contextId and negotiation id, with taskId-less
follow-up sends). Terminal responses never restart negotiation; ordinary `INPUT_REQUIRED` fails explicitly. Invalid
negotiation metadata on a bare message also fails explicitly instead of being treated as a normal response. The host validates/interprets the proposal and
generates the final Accept/Reject/Abort with its own A2A-T client. Use `A2atMessages.contextOf(request.received())` to
obtain the received context; reply with the same id, round and maxRounds. The last allowed round can still be answered.
Do not call nextRound for an ending reply or return a new Propose.

Return `new NegotiationReply.Send(content)` to send that exact content. Return `new NegotiationReply.Stop(code, reason)`
to stop without generating Abort content; the engine then cancels the known non-final A2A task as lifecycle cleanup.
Repeated task/session/round events do not repeat the callback or submission.
Unchanged waiting state is observed with getTask.
`maxNegotiationExchanges` (default 3) bounds local interactions, independently of the SDK context's maxRounds. Timeout,
exhausted budget or a missing handler fails locally; no implicit Accept or synthesized Abort. Accept/Reject ACKs in
SUBMITTED/WORKING remain pending and are observed without resending the command. A business-sent Abort is never
task success, even if the dispatched agent acknowledges it with COMPLETED.

Authorization-T and Notification-T are independent of the DAG. The host generates content and uses dedicated senders;
failure does not affect the workflow. Authorization policy controls only its own business action. Subscriptions stay
open until the host closes them.

## 6. Condition Routing

A step's `next` list holds `JumpCondition(step, condition)` entries. The routing rule is:

- **No `next`** - terminal; the step completes the branch.
- **Blank condition** - unconditional edge: activate it without calling `ControlPoint.onRoute`. Null, empty and
  whitespace-only values are all blank.
- **Nonblank condition** - conditional edge: invoke `ControlPoint.onRoute` once for that edge and activate it only when
  the returned `RouteDecision.allowed` is true.

All conditional edges are evaluated independently and may run concurrently. The engine waits for every decision before
atomically activating all unconditional and allowed conditional targets. Multiple true decisions therefore create a
parallel fan-out; all false decisions are valid and end the branch when no unconditional target exists. Callback
failure, timeout or null fails routing before any successor is dispatched. Route failures identify the source and target
edge and preserve the original cause. Duplicate targets from the same source are rejected during graph validation.

---

## 7. Event Model

Events are emitted to an optional `EventCallback` as stable string types (`EventType`). They are grouped by origin:

- **Runner lifecycle** - `start`, `complete`, `close`
- **Step / task execution** - `step_start`, `step_complete`, `task_request`,
  `task_response`, `task_status_changed`, `route_decision`,
  `workflow_complete`
- **Agent traffic** - `agent_request`, `agent_response`,
  `agent_status_update`, `agent_artifact_update`, `agent_message_event`
- **In-workflow A2A-T extensions** - `negotiation_request`, `negotiation_resolved`,
  `negotiation_failed`
- **Failure** - `error`, emitted on step failure by the executor and on final failure by the runner

`authorization_request`, `authorization_resolved`, and `notification` currently remain reserved
`EventType` constants; the workflow event stream does not emit them. Independent authorization results are handled
through the `ExtensionSender` result, and subscription events through the
`NotificationSubscription` callback.

---

## 8. Interaction Sequences

```mermaid
sequenceDiagram
    participant H as Host callbacks + A2A-T client
    participant E as Workflow engine
    participant A as Dispatched agent
    E->>H: onTask(TaskRequest + upstream window)
    H->>H: Generate/validate final content
    H-->>E: MessageContent
    E->>A: A2A envelope + unchanged content
    opt INPUT_REQUIRED with valid Propose
        A-->>E: Task status + Negotiation-T Propose
        E->>H: onNegotiation(originalSubmission, received, history)
        H->>H: Validate proposal and generate reply
        H-->>E: Send(MessageContent) or local Stop
        E->>A: Same task/context with final reply content
    end
    A-->>E: Task result / artifacts
    E->>H: onSelfTask(selected complete upstream results)
    H-->>E: TaskResult
```

```mermaid
sequenceDiagram
    participant H as Host + A2A-T client
    participant ES as Independent ExtensionSender
    participant A as Dispatched agent
    H->>H: Generate final authorization content
    H->>ES: sendAuthorization(agent, content)
    ES->>A: One-shot authorization
    A-->>H: Independent result, never gates workflow
    H->>H: Generate final subscription content
    H->>ES: openNotification(agent, content, listener)
    ES-->>H: Registered handle
    ES->>A: Independent long-lived stream
    A-->>H: ACK via acknowledgement()
    A-->>H: listener(handle, ReceivedMessage)
    Note over H,ES: Task/result terminal statuses do not close the notification stream
    H->>ES: handle.close() on explicit cancellation/shutdown
    ES-->>H: completion() after stream exits
```

## 9. Dependencies

workflow-engine uses A2A Java `1.2.0.Final` (REST/JSON-RPC/gRPC), a matching gRPC runtime,
`net.openan.a2a-t.sdk:a2a-t-core:1.1.1`, `net.openan:observability-sdk:1.0.0` (pulled in transitively for
observability reporting by `ExecutePsop` and `WorkflowExecutionFactory`), Jackson and SLF4J, with Lombok at provided
scope. Execution reporting uses the JDK HTTP client, a durable local spool and the center's
`POST /api/v1/execution-events` endpoint; it adds no third-party transport dependency. Pure engine consumers do not transitively receive A2A-T
client/server, LLM, prompt or resources. Host agents explicitly depend on a2a-t-client; dispatched-agent services that
validate received content additionally use a2a-t-server. The `spring-boot-starter` module additionally brings
`a2a-java-sdk-server-common`, `a2a-java-sdk-transport-rest`, and `spring-boot-starter-web`/`spring-boot-autoconfigure`.
Registry/orchestration discovery is host-owned;
RegistryClient/LoadPsop are optional helpers.
Templates and slot schemas come from the pinned SDK jar, not sample resource overrides.

## 10. Design Decisions Summary

Final content is separate from protocol scheduling; hosts do not maintain A2A envelopes. Local multiple outputs and
complete remote evidence enter the selected upstream window without losing metadata or flattening arrays. Business owns
negotiation reply content; the engine owns association, deduplication and bounded waiting. Stop and Abort are distinct.
Pre-creation protocol errors are projected from the standard A2A error envelope to stable error codes; post-creation
business failures are reported through the task's terminal state.
Independent authorization/notification never gate the workflow; transport runtimes own separate instances and share the
same callback contract. Protocol logs
observe actual boundaries with mandatory redaction. Execution reporting is best effort and can never change a run's
result or host-visible events; observability consumes a host-owned `Observability` instance, and the engine core
never starts or closes the host's SDK. When `a2at.observability.enabled=true`, the Spring starter owns the
`ObservabilitySdk` bean. See [Integration guide](INTEGRATION_GUIDE.md).
