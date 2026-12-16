# 开发者指南

> **发布边界**：`1.0.0` 是本次提交准备的发布版本（标签 `v1.0.0`）；推送该标签后由发布流程发布到 Maven Central，Maven Central 目前已发布 `0.1.2` 及更早版本。本文按当前源码说明：中心独立 HTTP 认证/TLS、PSOP 账号登录、通知结果状态无关处理、执行上报与工作流观测均已包含在 `1.0.0` 中。源码 revision=1.0.0-SNAPSHOT 是开发坐标，不是更新的正式版本。

本指南面向贡献者和希望理解内部架构、扩展 SDK 或提交补丁的高级用户。

## 1. 安装

在 `pom.xml` 中添加：

```xml
<dependency>
    <groupId>net.openan.workflow.sdk</groupId>
    <artifactId>workflow-engine</artifactId>
    <version>1.0.0</version>
</dependency>
```

推送 `v1.0.0` 标签后由发布流程将 `1.0.0` 发布到 Maven Central；当前仓库构建版本为 `1.0.0-SNAPSHOT`。

引擎会传递性引入 A2A 协议 SDK（`a2a-java-sdk-client`，含 REST、JSON-RPC、gRPC 传输） 和最小 A2A-T 核心（`a2a-t-core`）。生成 A2A-T 内容的宿主智能体显式依赖 a2a-t-client，校验接收内容的被调度智能体服务另引入 a2a-t-server。

## 2. 核心概念

| 层级    | 入口                    | 职责                                        | 你需要提供                             |
|---------|-------------------------|---------------------------------------------|----------------------------------------|
| 2（高） | `ExecutePsop.builder()` | 事件收集、生命周期、onFinish                | ControlPoint + AgentCards + 配置       |
| 1（中） | `WorkflowExecutor`      | DAG 遍历、上下文、下发（onTask/onSelfTask） | ControlPoint + EngineClient + Workflow |
| 0（低） | `WorkflowEngineClient`  | A2A 发送、响应提取                          | AgentCards + A2AJavaClientRuntime      |

## 3. 实现 ControlPoint

```java
interface ControlPoint {
    static Builder builder();

    CompletableFuture<MessageContent> onTask(TaskRequest request);
    CompletableFuture<TaskResult> onSelfTask(TaskRequest request);
    CompletableFuture<RouteDecision> onRoute(RouteRequest request);
    CompletableFuture<NegotiationReply> onNegotiation(NegotiationRequest request);

    // 可选终态自动化状态钩子；未知时返回 Optional.empty()
    default Optional<Boolean> workflowAutomated(boolean success) { return Optional.empty(); }
    default Optional<Boolean> stepAutomated(String stepName, boolean success) { return Optional.empty(); }
}
```

onTask 返回最终 parts/metadata/extensions，引擎封装发送，不再生成或改写内容。onSelfTask 返回本地 TaskResult；onRoute
对一条条件边独立返回放行或拒绝；onNegotiation 返回 Send 或 Stop。无条件边不调用 onRoute 并始终放行。未实现的回调明确失败，
不回显成功、不默认放行条件边、不自动同意。
`workflowAutomated`/`stepAutomated` 供观测上报标注工作流或步骤的终态自动化状态；宿主无该信息时返回默认的
`Optional.empty()`。
字段与完整示例见 [业务回调集成契约](BUSINESS_CALLBACKS.md)。

```java
ControlPoint callbacks = ControlPoint.builder()
    .onTask(request -> CompletableFuture.completedFuture(
        MessageContent.text(request.getInstruction())))
    .onSelfTask(request -> CompletableFuture.completedFuture(
        TaskResult.success(List.of(Map.of(
            "sourceResults", request.getWorkflowInput().upstreamResults())))))
    .onRoute(request -> CompletableFuture.completedFuture(
        RouteDecision.deny("Replace with host condition evaluation")))
    .onNegotiation(request -> CompletableFuture.completedFuture(
        new NegotiationReply.Stop("manual.required", "Manual confirmation required")))
    .build();
```

## 4. 通过 Builder 执行（推荐）

```java
ExecutionResult result = ExecutePsop.builder()
        .psop(workflow)
        .agentCards(agentCards)
        .controlPoint(new MyControlPoint())
        .runtimeIntent("分析服务异常")
        .lang("zh")
        .sslVerify(false)
        .credentialsConfigPath("agent_credentials.json")
        .eventCallback(new EventCallback())
        .onFinish((r, e) -> {
            persist(r);
            return CompletableFuture.completedFuture(null);
        })
        .execute()
        .join();
```

必填：`psop`、`controlPoint`。其余有合理默认值。
`onFinish` 接受异步 `BiFunction<..., CompletableFuture<Void>>`
和同步 `BiConsumer` 两种重载。

## 5. 事件类型

事件来自三层：运行器（生命周期括号）、执行器（步骤/任务/路由）、引擎客户端（智能体流量、协商）。

| 事件                    | 层级           | 触发时机                                           | 关键数据                                                        |
|-------------------------|----------------|----------------------------------------------------|-----------------------------------------------------------------|
| `start`                 | 运行器         | 工作流开始                                         | `workflow`、`steps`、`executionId`                              |
| `step_start`            | 执行器         | 步骤开始                                           | `step`                                                          |
| `task_request`          | 执行器         | 子任务下发到 `onTask`/`onSelfTask`                 | `step`、`agent`、`task`                                         |
| `task_response`         | 执行器         | 远端任务完成或 onSelfTask 返回 TaskResult          | `step`、`agent`、`task`、`outputs`                              |
| `task_status_changed`   | 执行器         | 任务结束时上报一次终态（success/failed/cancelled） | `step`、`subtask_index`、`agent`、`taskId`、`status`            |
| `route_decision`        | 执行器         | 路由阶段成功后记录一条出边的判断结果               | `step`、`next`、`condition`、`conditional`、`allowed`、`reason` |
| `step_complete`         | 执行器         | 步骤完成                                           | `step`、`results`                                               |
| `workflow_complete`     | 执行器         | 步骤图执行结束（成功或失败均触发）                 | `success`                                                       |
| `agent_request`         | engine client  | 准备下发（不是 wire 日志）                         | `agent`, `content`                                              |
| `agent_response`        | engine client  | 远端响应已组装                                     | `agent`, `response`, `receivedMessages`                         |
| `agent_status_update`   | 引擎客户端     | 智能体 SSE 状态更新                                | `agent`、`state`、`is_final`                                    |
| `agent_artifact_update` | 引擎客户端     | 智能体 SSE 产物更新                                | `agent`、`artifact_name`、`text`                                |
| `agent_message_event`   | 引擎客户端     | 智能体 SSE 独立消息（任务生命周期之外）             | `agent`、`role`、`text`                                         |
| `negotiation_request`   | engine client  | 有效 Propose 进入业务接管                          | `agent`, `request`, `exchange`                                  |
| `negotiation_resolved`  | engine client  | 宿主 Send 通过关联检查；不等于任务成功             | `agent`, `reply`, `exchange`                                    |
| `negotiation_failed`    | engine client  | 本地协商交互失败                                   | `agent`, `exchange`, `errorType`                                |
| `complete`              | 运行器         | 工作流成功                                         | `history`、`step_outputs`                                       |
| `error`                 | 运行器或执行器 | 工作流失败                                         | 运行器：`error`、`history`；执行器：`step`、`results`           |
| `close`                 | 运行器         | 清理完成                                           | （空）                                                          |

`authorization_request`、`authorization_resolved` 和 `notification` 仅是 `EventType` 中的保留常量，事件流不会上报这些事件。
独立授权结果由 `ExtensionSender` 的返回值处理，订阅事件由 `NotificationSubscription` 回调处理。

## 6. 中间层（Layer 1: WorkflowExecutor）

```java
WorkflowEngineClientConfig clientConfig = WorkflowEngineClientConfig.builder()
        .sslVerify(true)
        .credentialsConfigPath("etc/conf/agent_credentials.json")
        .build();
try (A2ATransport transport = new A2ATransport(agentCards, a2aRuntime, clientConfig);
     DefaultWorkflowEngineClient client = new DefaultWorkflowEngineClient(transport, clientConfig)) {
    WorkflowExecutor executor = new WorkflowExecutor(
            workflow,
            controlPoint,
            client,
            new EventCallback(),
            "分析请求",
            "zh"
    );
    ExecutionResult result = executor.run().join();
}
```

transport 接管传入 runtime（`a2aRuntime=null` 时创建默认 runtime）。使用专用 runtime，不传入其他组件拥有的共享实例；示例中的非 owning client 先关闭，再关闭 transport。AgentCards、workflow 和 controlPoint 由宿主提供，CA 与客户端证书按部署要求配置。

### 6.1 协商自动循环

宿主业务需要允许当前任务协商时，在首轮 Task-T `MessageContent` 上调用
`withExtension(A2ATExtension.NEGOTIATION_T.uri())`。AgentCard 声明或实现协商回调不会自动增加请求头；引擎只把业务选择映射到
`message.extensions` 和 `A2A-Extensions`。

只有远端 `INPUT_REQUIRED` 或无任务裸 message 携带有效 Negotiation-T Propose 才进入 `onNegotiation`（后者对应
A2A-T 先协商后建任务模式：按 contextId 与协商 id 关联，续发请求不带 taskId）。 终态不会重启协商，普通 INPUT_REQUIRED
明确报告不支持的交互；无任务裸 message 上的无效协商元数据同样显式失败，不会静默当作普通结果。 宿主自行校验、理解 Propose，并用自己的 A2A-T client 生成最终 Accept/Reject/Abort。 通过
`A2atMessages.contextOf(request.received())` 取得收到的上下文； 结束回复保持相同 id、round、maxRounds，最后允许的一轮仍可回答，不自行
nextRound 或返回新 Propose。

返回 `new NegotiationReply.Send(content)` 发送最终内容；返回 `new NegotiationReply.Stop(code, reason)` 时不生成 Abort 内容，
引擎随后通过取消已知的非终态 A2A 任务完成生命周期清理。同一任务／会话／轮次的重复等待事件不会重复回调、重复提交；未变化状态通过
getTask 观察。
`maxNegotiationExchanges` 默认 3，是独立于 SDK context.maxRounds 的本地交互资源预算。 超时、预算耗尽、回调缺失均明确失败，不默认
Accept，也不自动生成 Abort。 Accept/Reject 的 SUBMITTED/WORKING ACK 仍需等待任务结果，不重发原命令。 业务发送 Abort 后，即使远端用
COMPLETED 确认，也不能判为任务成功。

### 6.2 工作流模型字段

| 字段                  | 位置                  | 含义                                                                                                                                                        |
|-----------------------|-----------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `steps[].stepType`    | `WorkflowStep`        | `ALL_SUCCESS`（默认）：所有子任务必须成功；`ANY_SUCCESS`：任一成功即可；`SELF_LOOP`：宿主智能体通过 `onSelfTask` 本地处理（不向命名智能体发送 A2A-T 消息）。 |
| `steps[].subtasks[]`  | `Task`                | 每个含 `agent`、`skill`、`description`。每个子任务触发一次 `onTask`（或 SelfLoop 的 `onSelfTask`）调用。                                                    |
| `steps[].next[]`      | `List<JumpCondition>` | 分支目标。`step` = 下一步名称；`condition` = 规则文本。                                                                                                     |
| `steps[].layer`       | `WorkflowStep`        | 编排层级提示；实际就绪条件由 DAG 前驱关系决定。                                                                                                             |
| `steps[].contextFrom` | `WorkflowStep`        | 选择传入 `workflowInput.upstreamResults` 的步骤；省略 = 直接前驱，`[]` = 不聚合，`"*"` = 所有祖先，或显式指定祖先名称。                                     |

### 6.3 AgentCard 类型

Java SDK 全程使用 `org.a2aproject.sdk.spec.AgentCard`（强类型 record）。
`RegistryClient.fetchAgentCards()` 返回 `List<Map<String, Object>>`（从 OpenAPI 格式规范化）。 使用
`AgentCardJacksonModule` 和 Jackson 将 JSON 反序列化为 `AgentCard`：

```java
ObjectMapper mapper = new ObjectMapper()
        .registerModule(new AgentCardJacksonModule());
AgentCard card = mapper.readValue(json, AgentCard.class);
```

## 7. 智能体认证

当 AgentCard 声明 `securitySchemes` 时，`DefaultWorkflowEngineClient` 通过
`AgentCredentialService` 登录，缓存 token `token_ttl` 秒，并将认证头附加到出站请求。

### 7.1 凭证文件

```json
{
  "Dispatched Agent": {
    "bearerAuth": {
      "login_url": "https://127.0.0.1:8080/auth/login",
      "method": "POST",
      "request_fields": {
        "username": "...",
        "password": "..."
      },
      "token_field": "access_token",
      "token_ttl": 3600
    }
  }
}
```

密码支持 AES-GCM 加密（`enc:<iv>:<ciphertext>` 前缀）。解密密钥从 `A2AT_CRED_KEY`
（显式实例配置 > OS 环境变量 > JVM 属性）读取；集成方负责配置加载，引擎不自动读取 `.env`。

### 7.2 自定义 AuthProvider

对于非标准认证（SSO、API Key、自定义 Header）：

```java
WorkflowEngineClientConfig.builder()
    .authProvider((agentName, agentCard, headers) -> {
        headers.put("Authorization", "Bearer " + mySsoToken);
        headers.put("X-Custom", "value");
    })
    .build();
```

### 7.3 凭证文件字段

| 字段                 | 必填 | 默认值             | 描述                                 |
|----------------------|------|--------------------|--------------------------------------|
| `login_url`          | 是   | -                  | 获取 access token 的 URL             |
| `method`             | 否   | `POST`             | HTTP 方法                            |
| `content_type`       | 否   | `application/json` | 内容类型                             |
| `request_fields`     | 否   | -                  | 请求体字段（覆盖 username/password） |
| `token_field`        | 否   | `accessSession`    | 点分隔的 token 路径                  |
| `token_ttl`          | 否   | `3600`             | Token 缓存 TTL（秒）                 |
| `auth_header`        | 否   | `Authorization`    | 自定义 Header 名                     |
| `auth_header_prefix` | 否   | （空）             | Token 前的前缀                       |
| `accept_header`      | 否   | -                  | Accept 头的值（头名固定为 `Accept`）       |

## 8. SSL / TLS

```java
WorkflowEngineClientConfig config = WorkflowEngineClientConfig.builder()
        .sslVerify(true)
        .caCertsPath("/etc/ssl/certs/ca-bundle.crt")
        .build();
```

仅在开发环境使用自签证书时设 `sslVerify=false`。

## 9. A2A-T 环境（.env）

引擎不读取 A2A-T .env，也不创建 LLM client。宿主智能体的业务回调需要 A2A-T 时，由宿主使用自有环境文件初始化 A2ATClient/A2ATServer，配置 provider/model/key/base URL 和 A2AT_LANGUAGE。样例中的 a2atEnvPath 不是引擎 builder 参数。被调度智能体凭据解密不与
LLM 配置耦合：内置凭据模式通过 WorkflowEngineClientConfig.builder().credentialEncryptionKey (key) 显式提供密钥， 再将配置好的
engineClient 传给 ExecutePsop。自定义 AuthProvider 自行管理 token 和配置。 测试使用当前 SDK SPI 的离线
provider，不覆盖模板，也不是生产失败兜底。

## 10. 集成模式

### SSE Server（Spring WebFlux）

每个宿主/中心地址共享一个账号 provider，不要按请求创建；登录与资源查询复用同一 TLS 策略，凭据从秘密环境获取。首次先在网页完成改密。AgentCard 独立使用 `RegistryClient(registryUrl, registryAuth, registryTls)`，不将编排账号 Token 复用于注册中心或 Agent。

```java
// Host-owned fields, constructed once; imports are in dev.openan.workflow.engine.registry.
private final TlsPolicy orchTls = TlsPolicy.strict();
private final HttpAuthProvider orchAuth = new OrchestrationAccountAuth(
        baseUrl, System.getenv("ORCH_USERNAME"), System.getenv("ORCH_PASSWORD"), orchTls);
```



```java
@GetMapping(value = "/execute/{psopId}", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
public Flux<String> execute(@PathVariable String psopId) {
    // LoadPsop is blocking; keep login/retrieval off the reactive event loop.
    return Mono.fromCallable(() -> LoadPsop.load(baseUrl, psopId, orchAuth, orchTls))
            .subscribeOn(Schedulers.boundedElastic())
            .flatMapMany(workflow -> Flux.create(sink -> {
                CompletableFuture<ExecutionResult> execution = ExecutePsop.builder()
                        .psop(workflow)
                        .agentCards(cards)
                        .controlPoint(cp)
                        .eventCallback(new EventCallback() {
                            @Override
                            public void onEvent(String type, Map<String, Object> data) {
                                sink.next(toJson(type, data));
                            }
                        })
                        .execute();
                execution.whenComplete((result, error) -> {
                    if (error != null) sink.error(error);
                    else sink.complete();
                });
                sink.onCancel(() -> execution.cancel(true));
            }));
}
```

响应式适配使用 `reactor.core.publisher.Mono/Flux`、`reactor.core.scheduler.Schedulers` 和 `org.springframework.http.MediaType`，由宿主设置 SSE 媒体类型及序列化，框架负责 SSE 帧格式。显式机器 Bearer 模式仍可用 `HttpAuthProvider.bearer(tokenSupplier)`，Token 生命周期由宿主负责。账号 PSOP 读取最多一次 401 续期/重试，不重放写请求。详见[账号接入](INTEGRATION_GUIDE.md)。

### 取消

`ExecutePsop.builder().execute()` 返回 `CompletableFuture`。`cancel(true)` 停止后续本地调度、忽略迟到回调并清理执行器拥有的资源。
集成方需要自行取消其 LLM/业务操作；已提交到远端的任务可能需要显式 cancelTask，本地取消不等于协议 Abort 或业务回滚。
`get(timeout)` 超时不会自动取消 Future，应在 finally 中显式取消未完成的执行。取消不会关闭独立授权/订阅通道。

## 11. 检查清单

1. 添加 Maven 依赖
2. 实现 `ControlPoint`（onTask 必须返回最终内容；包含本地任务、条件路由或协商时也实现对应回调）
3. 获取 AgentCards（从注册中心或 JSON 文件）
4. 加载 Workflow（通过 `LoadPsop` 或自行构建）
5. 配置 `.env` 和凭证文件
6. 调用 `ExecutePsop.builder().execute()`
7. 处理事件 + onFinish 持久化

### 协议日志 pretty 展示

协议日志默认以 pretty 形式展示：逐行打印头字段，缩进 JSON 正文。SSE 保留 id/event 等事件信息， JSON 在
`=== SSE data (JSON display; not wire text) ===` 与 `=== End SSE data ===` 之间单独展示， 不再为展开后的每行 JSON 添加
`data:` 前缀。多个事件各自保留边界。
`WORKFLOW_ENGINE_PROTOCOL_PRETTY=false`（环境变量或同名 JVM 属性）可保留脱敏后的原始正文展示。 pretty 只影响显示（JSON 缩进及
SSE 数据区标记），不改实际发送字节、metadata、数值或扩展头； 原始观测正文仍保留，SSE pretty 展示不是可直接重放的抓包。 JSON
字符串中的 `\\n` 保留转义，避免把业务字符串误写成非法 JSON；非 JSON／不完整正文保持原样。日志仍执行脱敏和容量限制。验证协商流量时，
检查 `A2A-Extensions: .../Negotiation-T/v1`；不存在专用的 Negotiation-T HTTP 头。正文检查对应 URI 的 metadata 和
`negotiationContext`，不要只检索大写 `NEGOTIATION-T`。

Java 枚举常量为 ALL_SUCCESS/ANY_SUCCESS/SELF_LOOP；显示/协议值为 AllSuccess/AnySuccess/SelfLoop。StepType.fromValue 接受两种形式，不代表另有三类步骤。
