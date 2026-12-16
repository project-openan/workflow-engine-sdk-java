# A2A-T Workflow Execution Engine (Java)

> **Release boundary**: `1.0.0` is the release prepared from this commit (tag `v1.0.0`); the release workflow publishes it to Maven Central when that tag is pushed, and Maven Central has published `0.1.2` and earlier. This guide follows current source: independent center HTTP authentication/TLS, PSOP account login, task-state-independent Notification-T handling, execution reporting and workflow observability are all included in `1.0.0`. Source revision=1.0.0-SNAPSHOT is a development coordinate, not a newer release.

[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)
[![Java](https://img.shields.io/badge/Java-17+-orange.svg)](https://adoptium.net/)
[![Maven](https://img.shields.io/badge/Maven-3.6+-red.svg)](https://maven.apache.org/)

A Java SDK embedded in a host agent for executing multi-agent workflows over the [A2A protocol](https://a2aproject.github.io/a2a-java/)
with [A2A-T](https://projects.tmforum.org/a2aproject/telecommunication/extensions/) telecom extensions.

The engine handles workflow scheduling, A2A envelopes, transport, task waiting, authentication and TLS. Host callbacks
return final message content and own any A2A-T generation, schema, validation or LLM calls.

## Features

- **A2A-T Extension Support**: Task-T (structured task prompts), Negotiation-T (host-activated auto negotiation loop),
  Authorization-T (independent authorization operation), Notification-T (independent long-lived SSE subscription)
- **Content-neutral callbacks**: final MessageContent, complete ReceivedMessage, local multi-output TaskResult and
  explicit NegotiationReply.Send/Stop
- **Minimal A2A-T dependency**: a2a-t-core only in the engine; content generation and template queries use the host's
  explicit a2a-t-client dependency
- **DAG Workflow Execution**: Parallel dispatch, self-loop steps, conditional routing
- **Multi-Protocol Transport**: REST, JSON-RPC, and gRPC auto-selected from AgentCard
- **Authentication**: Bearer token login with TTL cache, AES-256-GCM encrypted credentials, custom `AuthProvider`
- **HTTPS/TLS**: Configurable trust store, self-signed cert support for development
- **Execution reporting**: optional CloudEvents reporting of each run to the orchestration center
  (`ExecutionReporter` / `CenterExecutionReporting`), backed by a durable per-host spool with bounded
  replay, configurable content capture (`ContentCapture`; readable summaries by default, structured outputs
  only with a whitelist or `ContentCapture.all()`) and best-effort delivery
- **Workflow observability**: host-injected OpenAN `Observability` for workflow and step spans, metrics
  and lifecycle logs, including workflow name/session, step trace context and terminal automation-state
  hooks (the automation attributes require an Observability SDK release that defines them)
- **Protocol Logging**: actual HTTP/JSON-RPC boundaries and gRPC metadata/protobuf views;
  bodies default on at DEBUG with mandatory secret-field redaction

Protocol documents are integration inputs, not executable truth. The pinned A2A-T SDK templates, slot schemas,
canonical URIs, and validation results are authoritative. Protocol generation and validation fail closed; raw text is
never sent under an A2A-T URI as a fallback.

The SDK is embedded in a host agent. It schedules workflow tasks to dispatched agents and returns complete results to
the host callbacks. Task-T, Authorization-T, and Notification-T use independent transport/runtime/context instances.
Authorization and Notification are independently triggered host-agent operations rather than DAG nodes; a notification
subscription is independent of task/result status. It remains open while transport activity continues;
explicit cancellation, host shutdown, stream exit/error, or the configured idle timeout ends it.

## Quick Start

### 1. Add Maven dependency

This commit prepares `1.0.0`, which the release workflow publishes to
[Maven Central](https://repo.maven.apache.org/maven2/net/openan/workflow/sdk/) when the `v1.0.0` tag is pushed.

A2A-T SDK `1.1.1` is published to Maven Central. Maven resolves it automatically; no SDK source checkout or local SDK
build is required. The engine depends only on
`a2a-t-core`; host agents using content generation explicitly add `a2a-t-client:1.1.1`. A dispatched-agent service that
validates received extension content adds `a2a-t-server:1.1.1`. See the bilingual
[Developer Guide](docs/en/DEVELOPER_GUIDE.md) / [开发者指南](docs/zh/DEVELOPER_GUIDE.md) for dependency and
upgrade guidance.

```xml
<dependency>
    <groupId>net.openan.workflow.sdk</groupId>
    <artifactId>workflow-engine</artifactId>
    <version>1.0.0</version>
</dependency>
```

For Spring Boot server-side integration:

```xml
<dependency>
    <groupId>net.openan.workflow.sdk</groupId>
    <artifactId>spring-boot-starter</artifactId>
    <version>1.0.0</version>
</dependency>
```

### Agent credentials for the samples

The sample demos read `samples/src/main/resources/spn_agent_credentials.json`, which is
git-ignored. Copy `spn_agent_credentials.example.json` to that name to run against the bundled
demo OMC — the checked-in defaults pair with the demo's embedded OMC server. When targeting a
real OMC, replace the endpoint and user name, and encrypt the password with `CredentialCrypto`
(set `A2AT_CRED_KEY`, then use the `enc:`-prefixed output). Tests use the tracked test resource
and need no setup.

### 2. Execute a workflow

The complete, compiled example is [HostQuickStart.java](samples/src/main/java/dev/openan/workflow/engine/examples/demo/HostQuickStart.java).
It converts registry JSON maps to typed AgentCards, runs a remote task and local aggregation, cancels timed-out work,
and closes caller-owned transport resources. Run its main method in IDEA with three arguments: registry URL,
target AgentCard name, and credentials JSON path. First set `REGISTRY_API_TOKEN` from the registry's configured identity provider; the example fails locally when it is missing. Registry credentials are independent from agent credentials and `ORCH_USERNAME` / `ORCH_PASSWORD`. The registry and target agent must be reachable; TLS verification is enabled.

```java
// In the samples module; HostQuickStart is example source, not a class shipped in the SDK jar.
HostQuickStart.main(new String[] {
    "https://registry.example.com",
    "Your Agent Name",
    "/secure/credentials.json"
});
```

This minimal example sends plain A2A content. For Task-T, Negotiation-T, Authorization-T and Notification-T content
generation/validation in host-agent business callbacks, follow the business callback guide.

Final content callbacks, complete dependency inputs and negotiation
Send/Stop: [English](docs/en/BUSINESS_CALLBACKS.md) / [中文](docs/zh/BUSINESS_CALLBACKS.md).

## Architecture

```mermaid
graph TD
    L2["Layer 2 — Orchestration<br/>ExecutePsop<br/>lifecycle, event stream, onFinish hook"]
    L1["Layer 1 — Traversal<br/>WorkflowExecutor<br/>DAG walk, parallel dispatch, context assembly, routing"]
    L0["Layer 0 — Transport<br/>WorkflowEngineClient / A2ATransport<br/>A2A send, auth, extensions, SSL, SSE"]
    F["Foundation — Decision<br/>ControlPoint<br/>user-implemented business decisions"]

    L2 --> L1 --> L0
    L0 -.-> F
```

| Layer      | Entry Point                             | Responsibility                                                                   |
|------------|-----------------------------------------|----------------------------------------------------------------------------------|
| High       | `ExecutePsop.Builder`                   | Event stream, lifecycle, `onFinish` persistence                                  |
| Mid        | `WorkflowExecutor`                      | DAG traversal, context assembly, ControlPoint dispatch                           |
| Low        | `WorkflowEngineClient` / `A2ATransport` | A2A send, auth, extensions, SSL, SSE normalization                               |
| Foundation | `ControlPoint`                          | User-implemented business decisions (onTask, onSelfTask, onRoute, onNegotiation) |

## Package Structure

```mermaid
graph TD
    root["dev.openan.workflow.engine"]
    client["client<br/>A2A transport, auth, extensions"]
    control["control<br/>User decision interfaces"]
    core["core<br/>DAG traversal, context assembly"]
    model["model<br/>Data models"]
    o11y["observability<br/>Workflow and step signals"]
    registry["registry<br/>LoadPsop, RegistryClient"]
    runner["runner<br/>ExecutePsop entry point"]
    util["util<br/>Sensitive data redaction"]

    root --> client
    root --> control
    root --> core
    root --> model
    root --> o11y
    root --> registry
    root --> runner
    root --> util
```

| Package    | Key Classes                                                                                                                                                                                              | Description                                                 |
|------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------------------------------|
| `client`   | `WorkflowEngineClient`, `DefaultWorkflowEngineClient`, `ExtensionSender`, `A2ATransport`, `AuthProvider`, `WorkflowEngineClientConfig`, `CredentialCrypto`, `AgentCardJacksonModule` | Public transport, authentication, extension, and runtime APIs |
| `control`  | `ControlPoint`, `DefaultControlPoint`, `EventCallback`, `EventType`, `NegotiationStrategy`                                                                                                               | User-facing decision interfaces                             |
| `core`     | `WorkflowExecutor`, `ContextBuilder`                                                                                                                                                                     | DAG traversal, context assembly                             |
| `model`    | `Workflow`, `WorkflowStep`, `Task`, `TaskRequest`, `MessageContent`, `TaskResult`, `NegotiationRequest`, `NegotiationReply`, `ExecutionResult`                                                           | Data models                                                 |
| `observability` | `WorkflowObservability` | Workflow and step spans, metrics and lifecycle logs forwarded to a host-provided `Observability` API |
| `registry` | `LoadPsop`, `RegistryClient`, `CenterExecutionReporting`, `OrchestrationAccountAuth`, `HttpAuthProvider`, `TlsPolicy` | PSOP loading, AgentCard registry and orchestration-center reporting |
| `util` | `SensitiveDataRedactor` | Shared sensitive-data redaction |
| `runner`   | `ExecutePsop`, `ExecutionReporter`, `ContentCapture`, `WorkflowExecutionFactory` | Workflow execution entry point and execution reporting |

> **Note:** `LlmHelper` lives in the **samples** module (`dev.openan.workflow.engine.examples`), not in the `client`
> package. The workflow engine itself does not call an LLM directly.

## Documentation

### English

- [Integration Guide](docs/en/INTEGRATION_GUIDE.md) - Setup, configuration, secondary development
- [API Reference](docs/en/API_REFERENCE.md) - Public interface and class documentation
- [Business Callback Contract](docs/en/BUSINESS_CALLBACKS.md) - Host-agent callback inputs, outputs, and ownership
- [Design Document](docs/en/DESIGN.md) - Architecture, module structure, design decisions
- [Developer Guide](docs/en/DEVELOPER_GUIDE.md) - Internal architecture, contribution, debugging

### 中文

- [集成指南](docs/zh/INTEGRATION_GUIDE.md) - 安装、配置、二次开发
- [API 参考](docs/zh/API_REFERENCE.md) - 公共接口和类文档
- [业务回调集成契约](docs/zh/BUSINESS_CALLBACKS.md) - 宿主智能体回调的输入、输出与职责边界
- [架构设计](docs/zh/DESIGN.md) - 架构、模块结构、设计决策
- [开发者指南](docs/zh/DEVELOPER_GUIDE.md) - 内部架构、贡献、调试

Repository policies and history: [Changelog](CHANGELOG.md) · [Contributing](CONTRIBUTING.md) ·
[Security](SECURITY.md) · [Maintainers](MAINTAINERS.md).

## Modules

| Module                | Description                                                   |
|-----------------------|---------------------------------------------------------------|
| `workflow-engine`     | Core SDK: workflow execution, A2A transport, extensions, auth |
| `spring-boot-starter` | Spring Boot auto-configuration for the A2A server side and optional workflow observability |
| `samples`             | Demo applications (embedded + Spring Boot variants)           |

## License

[Apache License 2.0](LICENSE)

## Verification

Run `mvn -B clean verify` before release. The reactor verifies the engine, Spring Boot starter, callback examples,
protocol transport, negotiation, independent extension lifecycles, cancellation, error propagation, and credential
redaction. These automated tests use controlled fixtures; production endpoints, identity services, and live model
providers require a separate acceptance record.
