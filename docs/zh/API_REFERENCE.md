# A2A-T 工作流执行引擎 - 接口说明书

## 包总览

| 包                                    | 说明                                  |
|---------------------------------------|---------------------------------------|
| `dev.openan.workflow.engine.client`   | A2A 消息传输、认证、扩展、配置        |
| `dev.openan.workflow.engine.control`  | 用户决策点和事件系统                  |
| `dev.openan.workflow.engine.core`     | DAG 遍历引擎和上下文组装              |
| `dev.openan.workflow.engine.model`    | 数据模型（Workflow、Task、Result 等） |
| `dev.openan.workflow.engine.observability` | 工作流与步骤观测信号上报         |
| `dev.openan.workflow.engine.registry` | PSOP 加载、AgentCard 注册与中心执行上报 |
| `dev.openan.workflow.engine.runner`   | 工作流执行入口、上报与观测辅助        |
| `dev.openan.workflow.engine.spring`   | Spring Boot 服务端与工作流观测自动配置（starter） |
| `dev.openan.workflow.engine.util`     | 诊断日志脱敏（SensitiveDataRedactor） |

---

## dev.openan.workflow.engine.runner

### ExecutePsop

工作流执行入口。使用 Builder 模式。

#### ExecutePsop.Builder

| 方法                                     | 类型 | 默认值      | 说明                                                                                            |
|------------------------------------------|------|-------------|-------------------------------------------------------------------------------------------------|
| `psop(Workflow)`                         | 必填 | -           | PSOP 工作流定义                                                                                 |
| `agentCards(List<AgentCard>)`            | 可选 | `List.of()` | 被调度智能体的 AgentCard；存在远程步骤且未传入已配置 `engineClient` 时必须提供                  |
| `engineClient(WorkflowEngineClient)`     | 可选 | null        | 预配置客户端（null=自动创建）；传入后不可再设置 AgentCard、runtime、TLS 或 credentials 构造参数 |
| `controlPoint(ControlPoint)`             | 必填 | -           | 用户决策实现                                                                                    |
| `runtimeIntent(String)`                  | 可选 | `""`        | 自然语言意图，用于上下文组装                                                                    |
| `lang(String)`                           | 可选 | `"zh"`      | 语言提示（`"zh"` 或 `"en"`）                                                                    |
| `credentialsConfigPath(String)`          | 可选 | null        | 凭证 JSON 文件路径                                                                              |
| `sslVerify(boolean)`                     | 可选 | `true`      | 是否验证 TLS 证书                                                                               |
| `caCertsPath(String)`                    | 可选 | null        | CA 证书 PEM 文件路径                                                                            |
| `a2aClientRuntime(A2AJavaClientRuntime)` | 可选 | null        | 自定义运行时（null = 自动创建）                                                                 |
| `eventCallback(EventCallback)`           | 可选 | null        | 实时事件回调                                                                                    |
| `onFinish(BiConsumer)`                   | 可选 | null        | 执行完成回调（同步）                                                                            |
| `onFinish(BiFunction)`                   | 可选 | null        | 执行完成回调（异步，返回 `CompletableFuture<Void>`）                                            |
| `onEvent(Function)`                      | 可选 | null        | 单事件转换钩子                                                                                  |
| `observability(Observability)`           | 可选 | null        | 宿主创建的观测 API，上报工作流与步骤信号                                                        |
| `reporter(ExecutionReporter)`            | 可选 | null        | 自定义执行上报器（null = 不启用）                                                               |
| `observationContext(String, String)`     | 可选 | null        | 中心上报的业务引用与 traceparent（W3C Trace Context）                                           |
| `observationContext(String, String, String)` | 可选 | null    | 同上并附加 tracestate                                                                           |

```java
ExecutionResult result = ExecutePsop.builder()
        .psop(workflow)
        .agentCards(cards)
        .controlPoint(cp)
        .runtimeIntent("分析请求")
        .sslVerify(false)
        .execute()
        .get(10, TimeUnit.MINUTES);
```

**返回：** `CompletableFuture<ExecutionResult>`

### ExecutionReporter

单个上报源的可选 CloudEvents 上报器。它持有持久化 spool 目录、写入线程和 HTTP 发送线程。上报是尽力而为的：启动、捕获或发送失败不会改变工作流结果或宿主看到的事件。宿主已使用自身账号访问中心时优先使用 `CenterExecutionReporting`；仅当上报源与凭据单独签发时才直接构造 `ExecutionReporter`。

```java
ExecutionReporter(URI endpoint, String token, String source, Path spool)
ExecutionReporter(URI endpoint, String token, String source, Path spool, ContentCapture capture)
ExecutionReporter(URI endpoint, String token, String source, Path spool, ContentCapture capture, HttpClient http)
ExecutionReporter(URI endpoint, HttpAuthProvider auth, String source, Path spool, ContentCapture capture, HttpClient http)

boolean awaitDelivery(Duration timeout)
DeliveryStatus awaitDelivery(String executionId, Duration timeout)
void close()
```

- `endpoint` 为中心地址（批次发送到 `/api/v1/execution-events`）。非 `localhost`/`127.0.0.1`/`[::1]` 必须使用 HTTPS；HTTP 客户端不得跟随重定向。一个 spool 目录只能属于一个宿主进程。
- `token` 构造使用静态 Bearer；`HttpAuthProvider` 构造每批请求凭据，并在 401 后允许提供者续期一次。
- `awaitDelivery(timeout)` 等待全部排队观测被确认并从 spool 移除。`awaitDelivery(executionId, timeout)` 等待单次执行的终态确认，返回 `DeliveryStatus`：`ACKNOWLEDGED`、`PENDING`（超时内未确认，事件留在 spool 待重放）、`REJECTED`（中心永久拒绝该执行）或 `UNAVAILABLE`（start/end 事件未能入队）。
- `close()` 停止后台线程并给排队事件有限的送达时间。相同 endpoint/source/spool 下事件在重启后仍会重试。
- 通过 `ExecutePsop.Builder.reporter(...)` 将上报器挂到一次运行。
- `OPENAN_EXECUTION_SPOOL` 与 `OPENAN_EXECUTION_INSTANCE` 由 `CenterExecutionReporting` 解析；直接构造的上报器使用显式 `spool` 参数。

### ContentCapture

`record ContentCapture(int summaryChars, Set<String> outputKeys)` 选择上报器可发送的任务内容。

| 成员 | 说明 |
|------|------|
| `ContentCapture.DISABLED` | 仅状态：`new ContentCapture(0, Set.of())` |
| `summaries()` / `summaries(int)` | 每任务可读文本，不含结构化输出；无参形式使用 12000 字符预算 |
| `all()` / `all(int)` | 全部非敏感输出键及可读文本；无参形式使用 12000 字符预算 |
| `enabled()` | 是否保留任务文本（`summaryChars > 0`） |
| `outputKeys()` | `null` 表示全部输出键，空集合表示不输出，否则为白名单 |
| `SUMMARY_FIELD_LIMIT` | 2000 字符，中心顶层 `summary` 上限 |

`summaryChars` 限制在 0..12000。即使进入白名单，敏感凭据字段名也会被拒绝。由于 `outputKeys=null` 会带上全部非敏感结构化输出，需要限制披露的宿主应传显式白名单或使用 `ContentCapture.DISABLED`。自动 `CenterExecutionReporting` 使用 `ContentCapture.summaries()`。

### WorkflowExecutionFactory

```java
new WorkflowExecutionFactory(Observability observability)
ExecutePsop.Builder builder()
```

返回已携带宿主 `Observability` API 的 `ExecutePsop` builder，使工厂创建的每次运行都上报工作流和步骤信号。Spring starter 在 `a2at.observability.enabled=true` 时自动配置该工厂。

---

## dev.openan.workflow.engine.client

### WorkflowEngineClient

```java
CompletableFuture<SendMessageResult> sendTask(String agentName, MessageContent content);
CompletableFuture<SendMessageResult> sendTask(String agentName, MessageContent content,
    NegotiationStrategy negotiationStrategy);
CompletableFuture<SendMessageResult> sendTask(String agentName, MessageContent content,
    NegotiationStrategy negotiationStrategy, EventCallback invocationEvents);
CompletableFuture<SendMessageResult> sendWorkflowTask(TaskRequest request, MessageContent content,
    NegotiationStrategy negotiationStrategy, EventCallback invocationEvents);
CompletableFuture<SendMessageResult> getTask(String agentName, String taskId);
CompletableFuture<ListTasksResult> listTasks(String agentName, ListTasksParams params);
CompletableFuture<SendMessageResult> cancelTask(String agentName, String taskId);
CompletableFuture<SendMessageResult> subscribeToTask(String agentName, String taskId, Consumer<Map<String,Object>> callback);
long callbackTimeoutSeconds();
void setControlPoint(ControlPoint callbacks);
void setEventCallback(EventCallback callback);
void close();
```

`listTasks` 与 `cancelTask` 通过消息下发使用的同一 AgentCard、认证配置和自定义运行时暴露标准 A2A
任务管理操作。查询结果受认证身份权限约束，只包含当前身份可见的任务；调用方必须使用
`nextPageToken` 完成分页。关闭本地客户端或通知流不等同于取消远端任务。 当前 `subscribeToTask` 返回的 Future 表示订阅结果，不是底层
SSE 的独立关闭句柄；取消 Future 不保证终止传输。非终态订阅需要通过 owning Client/Runtime 的 `close()` 释放。

`sendTask` 在 DAG 外执行宿主提供的最终任务内容。每次调用使用新的 context，并复用工作流任务的发送、等待、查询和 Negotiation-T
闭环。重载方法接受本次调用独有的协商策略，不修改客户端级 ControlPoint。超时、缺少处理器或其他本地交互失败后，
如果已知远端任务仍处于非终态，客户端会先尝试取消，再以异常完成。`sendTask` 是公开任务提交的唯一名称；传输运行时内部仍可使用
A2A 标准动作名称 `sendMessage`。`sendWorkflowTask` 以执行器的 executionId 与逻辑任务 ID 发送 DAG 内任务；默认实现委托给
四参 `sendTask`，需要自定义的实现应覆写以复用调用级回调。

普通 A2A 内容不要求 Task-T；一旦激活 Task-T，就必须同时携带对应 metadata，且目标 AgentCard 必须声明支持 Task-T。

`onTask` 返回后由执行器内部调用 `sendTask`；`onTask` 不自行发送。内容是最终 parts/metadata/extensions，引擎只管理信封和交互，不创建
A2ATClient，不按
AgentCard 声明生成内容。模板查询和生成接口请直接使用宿主 SDK。

AgentCard 声明 Negotiation-T 不会激活协商。宿主业务需要允许当前任务协商时，在首轮 Task-T `MessageContent` 上调用
`withExtension(A2ATExtension.NEGOTIATION_T.uri())`；引擎将业务选择同步到消息扩展和 `A2A-Extensions` 请求头。
`onNegotiation` 或 `NegotiationStrategy` 只处理已收到的 Propose，不隐式修改首轮扩展。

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

### ExtensionSender

```java
CompletableFuture<SendMessageResult> sendAuthorization(String agentName, MessageContent content);
NotificationSubscription openNotification(String agentName, MessageContent content,
    BiConsumer<NotificationSubscription, ReceivedMessage> listener);
```

授权和订阅接收宿主生成的最终内容。三类操作使用独立 transport/runtime/context，成功与否不阻断工作流。openNotification 先注册
handle 再开始 I/O，监听器直接收到 handle 和完整 ReceivedMessage。acknowledgement() 是实际 ACK；超时失败。close()
请求关闭，completion() 在流真正退出后完成。
`heartbeat().lastEventAt()` 为兼容保留旧名称，实际表示最后一次传输活动；标准 SSE `: heartbeat`
会刷新它，但不会增加只统计已解码 A2A 业务事件的 `eventCount`。`lastBusinessEventAt()` 返回最近业务事件时间。

`new DefaultExtensionSender(transport)` 默认拥有并在 `close()` 时关闭 transport；仅当 transport 由其他组件统一管理时使用
`DefaultExtensionSender.nonOwning(transport)`，并由调用方关闭订阅和 transport。

### WorkflowEngineClientConfig

工作流引擎客户端的 Builder 配置。

| 属性                            | 类型           | 默认值 | 说明                                                                                                      |
|---------------------------------|----------------|--------|-----------------------------------------------------------------------------------------------------------|
| `sslVerify`                     | `boolean`      | `true` | HTTP/JSON-RPC 的 TLS 证书链验证；关闭时仍校验主机名并保留 mTLS 客户端身份。默认 gRPC 关闭时使用 plaintext |
| `caCertsPath`                   | `String`       | null   | CA 证书 PEM 文件路径                                                                                      |
| `clientCertPath`                | `String`       | null   | mTLS 客户端证书链路径；默认 gRPC 需配合 `sslVerify=true`                                                  |
| `clientKeyPath`                 | `String`       | null   | mTLS PKCS#8 PEM/DER 私钥路径                                                                              |
| `clientKeyPassword`             | `String`       | null   | 加密 PKCS#8 私钥密码                                                                                      |
| `crlPath`                       | `String`       | null   | HTTP/JSON-RPC 的 X.509 CRL 路径；默认 gRPC runtime 暂不支持并会拒绝启动                                   |
| `sendTimeoutSeconds`            | `long`         | `600`  | 任务/路由回调预算、SSE 等待与 Notification-T 空闲窗口，单位秒（默认 10 分钟）；`notificationAckTimeoutSeconds` 仅限制首次 ACK 等待 |
| `notificationAckTimeoutSeconds` | `long`         | `300`  | Notification-T 首个 ACK/事件等待时间（默认 5 分钟）                                                       |
| `taskPollIntervalMillis`        | `long`         | `20000`| SSE 流中途断开（如网关空闲超时掐流）后的兜底任务轮询间隔（默认 20 秒）。SSE 流存活期间（心跳仍在推送时）不会启动轮询 |
| `sendExecutorCoreSize`          | `int`          | `4`    | 发送线程池核心线程数                                                                                      |
| `sendExecutorMaxSize`           | `int`          | `16`   | 发送线程池最大线程数                                                                                      |
| `sendExecutorQueueCapacity`     | `int`          | `256`  | 发送线程池有界队列容量                                                                                    |
| `preferredProtocol` | `String` | null | 首选已声明的 AgentCard 协议；不区分大小写的取值为 `HTTP+JSON`、`JSONRPC`、`GRPC`（不是厂商名称）。 |
| `authProvider`                  | `AuthProvider` | null   | 自定义认证提供器                                                                                          |
| `credentialsConfigPath`         | `String`       | null   | 凭证 JSON 文件路径；显式配置缺失或损坏时启动失败                                                          |
| `credentialEncryptionKey`       | `String`       | null   | 宿主显式传入凭据解密密钥，不从 LLM .env 加载                                                              |
| `credentialsConfig`             | `Map`          | null   | 内联凭证配置；AgentCard 声明安全要求时必须匹配                                                            |
| `maxNegotiationExchanges`       | `int`          | `3`    | 本地交互预算，独立于 SDK maxRounds；耗尽仅本地失败                                                        |

`credentialsConfigPath` 与 `credentialsConfig` 是两种互斥的内置凭据来源，同时设置会在构建配置时失败。

```java
WorkflowEngineClientConfig config = WorkflowEngineClientConfig.builder()
        .sslVerify(true)
        .caCertsPath("ca.pem")
        .clientCertPath("client-cert.pem")
        .clientKeyPath("client-key.pem")
        .sendTimeoutSeconds(900)
        .notificationAckTimeoutSeconds(300)
        .credentialsConfigPath("creds.json")
        .maxNegotiationExchanges(5)
        .authProvider(myProvider)
        .build();
```

### AuthProvider

非标准认证机制的自定义认证提供器。

```java
public interface AuthProvider {
    void applyAuth(String agentName, AgentCard agentCard,
                   Map<String, String> headers);
}
```

每次消息发送时调用。`headers` 是可变 Map；直接添加 `Authorization`、自定义头等。`AuthProvider` 可作为唯一认证来源，包括
AgentCard 的 `securityRequirements` 非空但未配置 credentials 的场景。若同时配置 credentials，两者分别计算后合并；若同名
Header 生成不同值，引擎会抛出 `SecurityException`，不会静默覆盖。

### A2atMessages

通过 MessageContent(parts, metadata, extensions) 提交自定义扩展内容，不注册引擎内容处理器。A2atMessages.from
(MetadataContent, List<Part<?>>) 保留 SDK metadata 原位置并激活对应 URI；公开的 contextOf(ReceivedMessage) 读取并检查规范协商上下文，Map 重载为包内实现，宿主不能调用。只有 a2a-t-core 依赖，没有内容生成或语义校验。

### A2AJavaClientRuntime

A2A SDK 消息传输运行时接口。完全替换传输实现（包括厂商 SDK 或非 HTTP 通道）时实现此接口。

```java
public interface A2AJavaClientRuntime {
    Iterable<ClientEvent> sendMessage(
            AgentCard agentCard, MessageSendParams params,
            ClientCallContext callContext,
            Consumer<ClientEvent> eventSink,
            Consumer<String> logSink);

    // Optional task operations; default implementations throw UnsupportedOperationException.
    default Task getTask(AgentCard card, String taskId, ClientCallContext context) {
        throw new UnsupportedOperationException();
    }
    default ListTasksResult listTasks(AgentCard card, ListTasksParams params, ClientCallContext context) {
        throw new UnsupportedOperationException();
    }
    default Task cancelTask(AgentCard card, String taskId, ClientCallContext context) {
        throw new UnsupportedOperationException();
    }
    default CompletableFuture<SendMessageResult> subscribeToTask(
            AgentCard card, String taskId, ClientCallContext context, Consumer<ClientEvent> sink) {
        throw new UnsupportedOperationException();
    }
    void close();
}
```

引擎提供默认实现 `DefaultA2AJavaClientRuntime`。如果只需改写 URI 或补充网关 Header，应继承默认实现并装饰已配置好的
`A2AHttpClient`，不需要重写消息发送、SSE 和标准 A2A 错误处理：

```java
public final class GatewayRuntime extends DefaultA2AJavaClientRuntime {
    @Override
    protected A2AHttpClient customizeHttpClient(A2AHttpClient httpClient) {
        return new GatewayHttpClientDecorator(httpClient);
    }
}
```

传入钩子的客户端已经带有引擎配置的 TLS、协议日志与错误处理。装饰器必须原样保留请求 Header、JSON Body、SSE
事件/异常/完成回调，并返回非 null 客户端。该钩子只作用于 REST/JSON-RPC HTTP 通道；gRPC 或完全不同的传输应实现
`A2AJavaClientRuntime`。

### ConversationScopedA2AJavaClientRuntime

可选的生命周期回调接口，适用于传输会话跨越多个 A2A 请求的运行时实现（例如网关登录需在所有协商轮次期间保持存活）。

```java
public interface ConversationScopedA2AJavaClientRuntime {
    void closeConversation(AgentCard agentCard, String contextId);
}
```

当运行时同时实现此接口时，引擎会在完整的发送 + 协商周期完成后调用 `closeConversation`——而不是每次 HTTP
请求之后。这样网关会话只会在逻辑会话结束后才释放。

与 `A2AJavaClientRuntime` 一起实现：

```java
public class MyGatewayRuntime
        implements A2AJavaClientRuntime, ConversationScopedA2AJavaClientRuntime {
    @Override
    public Iterable<ClientEvent> sendMessage(...) { ... }

    @Override
    public void closeConversation(AgentCard agentCard, String contextId) {
        // 释放网关会话
    }

    @Override
    public void close() { ... }
}
```

### AgentCardJacksonModule

用于反序列化 AgentCard JSON 的 Jackson 模块，包含安全方案归一化。处理 A2A SDK 强类型 `AgentCard` record 所需的 OpenAPI 格式
`securitySchemes` / `securityRequirements` 字段。

```java
ObjectMapper mapper = new ObjectMapper()
        .registerModule(new AgentCardJacksonModule());
// my_agent.json 为示意路径，替换为实际 AgentCard JSON
AgentCard card = mapper.readValue(
        new File("agentcard/my_agent.json"), AgentCard.class);
```

### AgentCardNormalizer

将原始 `Map<String, Object>`（注册中心 API 返回）归一化为 `AgentCard` 兼容格式的工具类。`RegistryClient.fetchAgentCards()`
内部使用。也作为公共静态方法供自定义归一化使用：

```java
Map<String, Object> normalized = AgentCardNormalizer.normalize(rawMap);
```

### 其他公开 client 类型

以下公开类型面向高级集成。除非需要自定义 runtime、观测适配或显式生命周期管理，优先使用上述高层接口。

| 类型                          | 用途                                                                                                |
|-------------------------------|-----------------------------------------------------------------------------------------------------|
| `A2ATExtension`               | 规范扩展名称与 URI                                                                                  |
| `A2ATransport`                | 底层传输、认证、响应组装与订阅生命周期                                                              |
| `DefaultWorkflowEngineClient` | `WorkflowEngineClient` 默认实现                                                                     |
| `DefaultExtensionSender`      | 基于 `A2ATransport` 的 `ExtensionSender` 默认实现；公开构造器拥有 transport，`nonOwning` 工厂不拥有 |
| `DefaultA2AJavaClientRuntime` | HTTP/JSON-RPC/gRPC 的默认 A2A Java SDK runtime                                                      |
| `CredentialCrypto`            | AES-GCM 凭据加密工具与命令行入口                                                                    |
| `EnvFileLoader`               | 显式加载宿主自有 `.env` 配置                                                                        |
| `SslContextFactory`           | 传输与发现辅助 API 的 TLS 上下文构造                                                                |
| `ProtocolResponses`           | A2A 事件与结果组装辅助方法                                                                          |
| `ClientEventMapper`           | 面向回调和诊断的稳定事件投影                                                                        |
| `WireLog`                     | 关联上下文与协议观测门面                                                                            |
| `RemoteA2AErrorException`     | 标准 A2A HTTP 错误投影（`code`、`status`、`message`、类型化详情及安全响应头）                       |

---

## dev.openan.workflow.engine.control

### ControlPoint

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
`workflowAutomated`/`stepAutomated` 是终态自动化状态查询钩子，供观测上报标注工作流或步骤是否由自动化执行；宿主无该信息时
返回默认的 `Optional.empty()`。

`DefaultControlPoint` 保留上述快速失败默认值，并可把 `onNegotiation` 委托给注入的
`NegotiationStrategy`。仅需定制协商策略时实现 `NegotiationStrategy.resolve(NegotiationRequest)`；同时需要定制任务、宿主本地任务或路由时，实现或构建完整 `ControlPoint`。
字段与完整示例见 [业务回调集成契约](BUSINESS_CALLBACKS.md)。

### EventCallback

```java
public class EventCallback {
    public void onEvent(String eventType, Map<String, Object> data) {
    }
}
```

重写此方法以接收实时执行事件。事件类型定义在 `EventType` 常量中。

### EventType

| 常量                     | 说明                                                               |
|--------------------------|--------------------------------------------------------------------|
| `STEP_START`             | 工作流步骤开始                                                     |
| `STEP_COMPLETE`          | 工作流步骤完成                                                     |
| `TASK_REQUEST`           | 任务分派给智能体                                                   |
| `TASK_RESPONSE`          | 收到任务响应                                                       |
| `TASK_STATUS_CHANGED`    | 已启动任务仅一次终态：`success`、`failed` 或 `cancelled`；`PENDING`/`RUNNING` 不产生事件 |
| `AGENT_REQUEST`          | 消息发送给智能体                                                   |
| `AGENT_RESPONSE`         | 收到智能体响应                                                     |
| `AGENT_STATUS_UPDATE`    | 智能体 SSE 状态更新                                                |
| `AGENT_ARTIFACT_UPDATE`  | 智能体 SSE artifact 更新                                           |
| `AGENT_MESSAGE_EVENT`    | 智能体 SSE 消息事件                                                |
| `NEGOTIATION_REQUEST`    | 智能体请求协商                                                     |
| `NEGOTIATION_RESOLVED`   | 补充信息已发送                                                     |
| `NEGOTIATION_FAILED`     | 协商无法解决                                                       |
| `AUTHORIZATION_REQUEST`  | 保留；当前不上报（授权结果经 `ExtensionSender` 返回）              |
| `AUTHORIZATION_RESOLVED` | 保留；当前不上报                                                   |
| `NOTIFICATION`           | 保留；当前不上报（订阅事件经 `NotificationSubscription` 回调送达） |
| `ROUTE_DECISION`         | 路由阶段成功后记录一条出边的放行或拒绝结果                         |
| `WORKFLOW_COMPLETE`      | DAG 调度结束，需检查 success；不代表全部节点成功执行               |
| `START`                  | 工作流执行开始                                                     |
| `COMPLETE`               | 工作流执行成功完成                                                 |
| `ERROR`                  | 工作流执行失败                                                     |
| `CLOSE`                  | runner 清理结束（`ExecutePsop` 返回前或关闭客户端前发出）          |

---

## dev.openan.workflow.engine.registry

### LoadPsop

从编排中心加载和搜索 PSOP 工作流。

#### load

```java
static Workflow load(String baseUrl, String psopId,
                     String accessToken, boolean sslVerify)
static Workflow load(String baseUrl, String psopId,
                     String accessToken, boolean sslVerify, LoadPsop.Timeouts timeouts)
static Workflow load(String baseUrl, String psopId,
                     HttpAuthProvider auth, TlsPolicy tls)
static Workflow load(String baseUrl, String psopId,
                     HttpAuthProvider auth, TlsPolicy tls, LoadPsop.Timeouts timeouts)

static Workflow load(String baseUrl, String psopId)
```

GET `/api/v1/orchestrate/psop/{psop_id}`。返回完整工作流（含步骤、子任务、路由条件）。

#### loadForExecution

```java
static LoadedPsop loadForExecution(String baseUrl, String psopId,
                                   HttpAuthProvider auth, TlsPolicy tls)
```

GET `/api/v1/orchestrate/psop/{psop_id}`。返回 `LoadedPsop(workflow, reportingSource)` record：工作流定义与中心随同一
认证响应提供的上报身份（`execution_reporting_source`）。中心未授权该 PSOP/账号上报时 `reportingSource` 为
`null`；需要上报时把该 record 传给 `CenterExecutionReporting.forPsop(...)`。

#### search

```java
static List<WorkflowSearchResult> search(
        String baseUrl, String intent, int topN,
        String accessToken, boolean sslVerify)
static List<WorkflowSearchResult> search(
        String baseUrl, String intent, int topN,
        String accessToken, boolean sslVerify, LoadPsop.Timeouts timeouts)
static List<WorkflowSearchResult> search(
        String baseUrl, String intent, int topN, HttpAuthProvider auth, TlsPolicy tls)
static List<WorkflowSearchResult> search(
        String baseUrl, String intent, int topN, HttpAuthProvider auth, TlsPolicy tls,
        LoadPsop.Timeouts timeouts)

static List<WorkflowSearchResult> search(
        String baseUrl, String intent)
```

POST `/api/v1/orchestrate/search`。返回按自然语言意图匹配的工作流摘要列表。

LoadPsop 的简便重载默认 `sslVerify=true`，使用 JVM 信任库并校验主机名。
显式传 `false` 时，仅该编排中心 HTTPS 连接跳过证书链和主机名校验，可免配本地 CA 文件联调。
服务端仍须提供 HTTPS 证书；此开关不绕过 mTLS，也不修改其他客户端或 JVM 的全局 TLS 策略。
生产环境必须保持验证并配置正确的服务端 SAN 与信任库；本设置不是引擎南向 HTTP/JSON-RPC 的 TLS 策略变更。`load` 默认连接与读取超时均为 30 秒；`search` 默认连接 30 秒、读取 120 秒，因为中心使用语言模型对目录排序。可通过 `new LoadPsop.Timeouts(connectTimeout, readTimeout)` 为单次调用设置正值。

### OrchestrationAccountAuth

```java
new OrchestrationAccountAuth(baseUrl, username, password, tls)
new OrchestrationAccountAuth(baseUrl, username, password, tls, loginTimeouts)
```

实现 PSOP 加载/搜索的 HttpAuthProvider，使用与网页相同的账号向
POST /api/v1/auth/token 发送 username/password JSON。共享实例懒登录并以
单调时钟缓存 opaque Bearer；到期重新登录，不是 OAuth2 refresh grant。
响应要求非空 access_token、Bearer token_type 和正整数 expires_in。
登录响应有大小上限；错误及畸形响应不保留原始正文或解析 cause。

LoadPsop 读/搜索与执行上报批次可在 401 后调用一次
HttpAuthProvider.onUnauthorized(uri, rejectedHeaders)。账号实现只使被拒绝
的缓存会话失效；外部 Bearer/自定义提供器默认返回 false，不参与自动重试。
403/服务错误不重试，不重放业务写入，不回退匿名或本地工作流。
账号凭据限定在本中心 PSOP API 与 `/api/v1/execution-events`，不跟随重定向。登录、LoadPsop 与上报传相同 TLS
策略；HTTP 明文传输密码，部署应优先使用验证对端的 HTTPS。

### RegistryClient

认证与 TLS 独立。HttpAuthProvider.bearer(tokenSupplier) 每次请求读取当前凭据；
OAuth2 获取/刷新由应用负责。LoadPsop 的 accessToken 改用 Authorization: Bearer，不进入查询参数。
HttpServiceException 提供 getStatusCode()、isAuthenticationFailure()，异常内容经过脱敏。
成功 HTTP 状态的 JSON/模型转换失败抛 HttpResponseException，提供 getStatusCode()；
不携带原始正文或解析 cause，避免异常链泄露凭据。
TlsPolicy.strict()/trustedCa() 校验证书链与主机名，insecure() 对当前客户端关闭两项校验，
mutualTls() 配置客户端身份。旧匿名 boolean 构造的 false 仍只关闭证书链校验；
新集成优先使用显式认证/TLS 构造。

双参数构造默认使用 30 秒完整响应截止时间。可通过
`new RegistryClient(url, sslVerify, Duration.ofSeconds(15))` 设置正值预算，包含响应正文读取；线程中断会取消待处理请求。
注册中心方法返回 JSON Map，使用 AgentCardJacksonModule 转换为 AgentCard，详见集成指南。


从注册中心获取和注册 AgentCard。

```java
new RegistryClient(url, HttpAuthProvider.bearer(tokenSupplier))
new RegistryClient(url, auth, TlsPolicy.strict())
new RegistryClient(url, auth, TlsPolicy.insecure(), Duration.ofSeconds(15))

List<Map<String, Object>> fetchAgentCards()

Map<String, Object> fetchAgentCard(String name)

Map<String, Object> fetchAgentCard(String name, String organization)

Map<String, Object> registerAgentCard(Map<String, Object> agentCard)
```

- `fetchAgentCards`：获取所有 AgentCard
- `fetchAgentCard`：按名称（可选按组织）获取单个 AgentCard
- `registerAgentCard`：注册 AgentCard

### CenterExecutionReporting

```java
new CenterExecutionReporting(String baseUrl, HttpAuthProvider auth, TlsPolicy tls)
new CenterExecutionReporting(String baseUrl, HttpAuthProvider auth, TlsPolicy tls, Path spool)
new CenterExecutionReporting(String baseUrl, HttpAuthProvider auth, TlsPolicy tls, Path spool, ContentCapture capture)

ExecutionReporter forPsop(LoadPsop.LoadedPsop psop)
ExecutionReporter activeReporter()
boolean isEnabled()
void close()
```

每个宿主进程一个上报会话，供所有工作流运行共享。它从 `baseUrl` 推导 `/api/v1/execution-events`，复用中心认证与 TLS 策略，并为第一个携带有效上报身份的 PSOP 创建一个 `ExecutionReporter`。当 PSOP 缺少 revision 或上报身份、会话已关闭、身份与已绑定身份不同，`forPsop` 返回 `null`；上报启动失败只记录日志，不会导致运行失败。`isEnabled()` 表示是否已绑定身份；`close()` 关闭上报器。

默认 spool 为 `~/.openan/execution-events`，可由 `OPENAN_EXECUTION_SPOOL` 覆盖，并可用 `OPENAN_EXECUTION_INSTANCE` 增加子目录（先系统属性，后环境变量）。一个目录只属于一个宿主进程。默认捕获策略为 `ContentCapture.summaries()`。认证提供者的 `onUnauthorized` 返回 true 时，上报批次在 401 后重试一次。

---

## dev.openan.workflow.engine.core

### WorkflowExecutor

中层 DAG 遍历引擎。遍历工作流步骤，通过 `ContextBuilder` 选择强类型上游执行结果，并行分派子任务，应用步骤成功策略（
`ALL_SUCCESS` / `ANY_SUCCESS` / `SELF_LOOP`），并路由到下一步。

SDK 用户通常不直接实例化——`ExecutePsop` 内部封装了它。供需要在不含 runner 生命周期管理的情况下运行遍历层的高级集成使用。

```java
WorkflowExecutor executor = new WorkflowExecutor(
        workflow, controlPoint, engineClient,
        eventCallback, runtimeIntent, lang);
ExecutionResult result = executor.run().join();
```

---

## dev.openan.workflow.engine.observability

### WorkflowObservability

```java
new WorkflowObservability(Observability observe, Workflow workflow, String executionId)
StepObservation startStep(WorkflowStep step, int index)
void finishStep(StepObservation step, boolean success, Throwable error)
void finishStep(StepObservation step, boolean success, Throwable error, Boolean automated)
<T> T withStepContext(StepObservation step, Supplier<T> action)
void withStepContext(StepObservation step, Runnable action)
void finishWorkflow(boolean success, Throwable error)
void finishWorkflow(boolean success, Throwable error, Boolean automated)
```

通过宿主提供的 `Observability` API 创建工作流 span 与各步骤 span，记录 `workflow.duration` / `step.duration`（秒）、`workflow.count` / `step.count` 指标与生命周期日志，并关闭 span。`ExecutePsop.Builder.observability(...)` 提供 `Observability` API，由 `WorkflowExecutor` 为本次运行创建 `WorkflowObservability`；Spring starter 提供 `Observability` 与 `WorkflowExecutionFactory` Bean。传给 SDK 的 span 名为 `workflow` 与 `step.<name>`；实际导出的 OTel 名称和可接受属性由宿主的 Observability SDK 定义。终态自动化属性（`workflow.automated`、`workflow.step.automated`）仅在所固定的 Observability SDK 定义它们时发送；本版本固定 `observability-sdk:1.0.0`，已定义这些属性；旧版 `0.0.1-rc.1` 未定义。

### 工作流自动化观测

实现 `ControlPoint.workflowAutomated(success)` 与 `stepAutomated(stepName, success)`，提供观测到的终态自动化状态。
仅当应用确认执行过程无人工介入时返回 `Optional.of(true)`，发生人工介入时返回 `Optional.of(false)`，状态未知时返回
`Optional.empty()`。回调在完成时触发，必须线程安全，且不决定执行成功与否。工作流级自动化状态上报到工作流 span、
终态日志与工作流指标；步骤级自动化状态仅上报到步骤 span 与终态日志。这些属性由本版本固定的 `observability-sdk:1.0.0` 定义；旧版 `observability-sdk:0.0.1-rc.1` 未定义 `workflow.automated` 与 `workflow.step.automated`，对应终态属性更新会被其 SDK 拒绝。

---

## dev.openan.workflow.engine.model

### Workflow

| 字段          | 类型                 | 说明           |
|---------------|----------------------|----------------|
| `id`          | `String`             | 工作流 ID      |
| `name`        | `String`             | 工作流名称     |
| `description` | `String`             | 描述           |
| `steps`       | `List<WorkflowStep>` | 有序工作流步骤 |
| `revision`    | `String`             | 修订号（编排中心返回，可为 null） |
| `workflowHost`| `String`             | PSOP 声明的执行宿主（可为 null）  |

静态方法：`Workflow.fromMap(Map<String, Object>)` 从编排中心 API 响应解析。
实例方法：`Workflow.declaredHost()` 返回 `Optional<String>`——`workflow_host` 与 `SelfLoop` 步骤中的 Agent 名合并去重判定；
出现多于一个不同宿主时抛 `IllegalArgumentException`，唯一宿主时返回该值。

### WorkflowStep

| 字段          | 类型                  | 默认值        | 说明                                                                       |
|---------------|-----------------------|---------------|----------------------------------------------------------------------------|
| `name`        | `String`              | -             | 步骤名（工作流内唯一）                                                     |
| `subtasks`    | `List<Task>`          | `List.of()`   | 此步骤分派的子任务                                                         |
| `next`        | `List<JumpCondition>` | `List.of()`   | 条件后续步骤                                                               |
| `layer`       | `int`                 | `0`           | 布局提示，仅为兼容 PSOP 保留；调度不使用                                   |
| `contextFrom` | `List<String>`        | null          | 聚合来源；省略 = 直接前驱，`[]` = 不聚合，`"*"` = 所有祖先，或指定祖先名称 |
| `stepType`    | `StepType`            | `ALL_SUCCESS` | 执行模式                                                                   |

### StepType

| 值            | 说明                                                                                    |
|---------------|-----------------------------------------------------------------------------------------|
| `ALL_SUCCESS` | 所有子任务必须成功                                                                      |
| `ANY_SUCCESS` | 任一子任务成功即可                                                                      |
| `SELF_LOOP`   | 宿主智能体通过 `onSelfTask` 本地处理，不发 A2A-T 消息。成功语义同 `ALL_SUCCESS`。       |

### TaskStatus

任务生命周期枚举，与 Python SDK 对齐。`TASK_STATUS_CHANGED` 事件只上报终态（`SUCCESS`、`FAILED`、`CANCELLED`）；`PENDING` 与 `RUNNING` 是模型值，不作为事件发出。

| 值          | 字符串        | 说明                 |
|-------------|---------------|----------------------|
| `PENDING`   | `"pending"`   | 任务已创建，尚未开始 |
| `RUNNING`   | `"running"`   | 任务进行中           |
| `SUCCESS`   | `"success"`   | 任务成功完成         |
| `FAILED`    | `"failed"`    | 任务失败             |
| `CANCELLED` | `"cancelled"` | 任务取消             |

### Task

| 字段          | 类型            | 说明                                        |
|---------------|-----------------|---------------------------------------------|
| `agent`       | `String`        | 智能体名称（匹配 AgentCard.name）           |
| `input`       | `BusinessInput` | 转发给回调的业务输入                        |
| `skill`       | `String`        | 智能体技能 ID                               |
| `description` | `String`        | 任务描述                                    |
| `status`      | `TaskStatus`    | 运行时状态（默认 PENDING；仅存在于执行器私有快照，不回写调用方实例） |

### JumpCondition

| 字段        | 类型     | 说明                                   |
|-------------|----------|----------------------------------------|
| `step`      | `String` | 下一步名称，或终止路由 `"end"`、`"retry"`、`"endNode"` |
| `condition` | `String` | 条件表达式（`"success"`、`"fail"` 等） |

### TaskRequest / BusinessInput

TaskRequest 使用 getXxx() 访问器：

| 字段                         | 含义                                                             |
|------------------------------|------------------------------------------------------------------|
| executionId / taskId         | 本地执行／逻辑任务标识，不是远端协议 ID                          |
| stepName / agentName / skill | 当前步骤、目标智能体和技能                                       |
| instruction / language       | 当前指令，不含引擎拼接的历史                                     |
| input                        | BusinessInput：文本或任意 JSON 可序列化数据，二选一，不含 schema |
| workflowInput                | WorkflowInput(runtimeIntent, upstreamResults)，与当前输入分离    |

BusinessInput.text(value) / BusinessInput.data(value) 创建输入快照。
WorkflowInput、UpstreamStepResult、ReceivedMessage、NegotiationRequest 等 record 使用 field() 访问器。
`BusinessValues.snapshot`、`map` 和 `list` 为宿主自有数据提供相同的防御性 JSON 快照；嵌套数组仍是独立值，返回集合不可修改。

| contextFrom   | 上游选择                         |
|---------------|----------------------------------|
| 未指定 / null | 已产生结果的直接前驱             |
| []            | 不聚合上游，runtimeIntent 仍保留 |
| ["*"]         | 已产生结果的全部祖先             |
| 显式祖先名称  | 按声明顺序选取对应结果           |

contextFrom 只选择证据，不建立执行依赖；依赖由 next 定义。 未知或非祖先名称、通配符与名称混用均非法；未激活分支不虚构结果。
引擎不把窗口附加到 instruction/parts，也不调用 LLM 映射上游；由宿主决定怎么消费或映射下游输入。

窗口结构：stepName → taskResults[] → outputs[] / receivedMessages[]。 TaskExecutionResult 还保留 agentName、skill、逻辑
taskId、taskDescription、status、 error、errorCode、errorDetails。多子任务不混合，嵌套数组仍作为一个输出项。 输出不要求来自
LLM，也不强制符合特定领域模板。

### MessageContent / ReceivedMessage

```java
record MessageContent(List<Part<?>> parts, Map<String,Object> metadata, Set<String> extensions) {}
record ReceivedMessage(MessageContent message, Map<String,Object> taskMetadata, List<Artifact> artifacts) {}
```

通过 MessageContent.text(text)、MessageContent.parts(parts) 或构造器创建快照。 TextPart、DataPart、FilePart 保留顺序及各自
metadata，文件引用不会自动下载。 MessageContent 不提供 role、目标、messageId、taskId、contextId 或认证头。 业务 metadata 中即使存在
contextId 字段，也不能覆盖真实 A2A 信封。

ReceivedMessage 分别保留消息 metadata、任务 metadata、artifact 身份及 parts/metadata，不互相覆盖。 message 可以为空；只有
metadata 的业务结果仍可从完整视图读取。 便利 outputs 按 artifact 与 part 顺序提取 TextPart 文本和 DataPart 数据； 没有
artifact 时，可提取成功终态或独立 Message 的正文。 FilePart 仅在完整视图提供。不解析文本、不拼接相邻文本、不拍平嵌套业务数组。
失败状态消息只保留作证据，不进入 outputs；已返回的有效部分 artifact 仍保留。 SSE append/replace 按 artifact 组装，最终快照不重复累加。

本地 onSelfTask 返回 TaskResult.success(List<Object>)，允许空列表； TaskResult.failure(code, message) 将错误与输出分开，builder
可保留有效部分输出。 远端 TaskResult 的 receivedMessages 是完整证据，便利输出由它派生。 远端 Task 只有 COMPLETED 才成功，独立
A2A Message 也可完成交互。 进度／协商提示不会因为含文本就变成工作流成功。

### NegotiationRequest / NegotiationReply

参见 [BUSINESS_CALLBACKS](BUSINESS_CALLBACKS.md).

### SendMessageResult

getReceivedMessages() 是保留层级的响应来源，getOutputs() 为便利投影；getTask()/getTaskState()
保留实际远端状态，failureCode/failureMessage 为独立本地交互失败。text 和扁平 metadata 仅用于传输诊断，不用它们代替完整业务响应。

### ExecutionResult

| 字段          | 类型               | 说明               |
|---------------|--------------------|--------------------|
| `success`     | `boolean`          | 工作流是否成功     |
| `history`     | `List<Map>`        | 每步执行历史       |
| `stepOutputs` | `Map<String, Map>` | 按步骤名索引的输出 |
| `error`       | `String`           | 错误信息（失败时） |

### RouteRequest / RouteDecision

`RouteRequest` 每次描述一条条件边，不再携带完整出边候选列表：

| 字段             | 类型                        | 说明                 |
|------------------|-----------------------------|----------------------|
| `executionId`    | `String`                    | 当前工作流执行标识   |
| `stepName`       | `String`                    | 源节点               |
| `nextStep`       | `String`                    | 当前边的目标节点     |
| `condition`      | `String`                    | 待判断的非空业务条件 |
| `workflowInput`  | `WorkflowInput`             | 协议无关的上下文窗口 |
| `currentResults` | `List<TaskExecutionResult>` | 源节点产生的任务结果 |

| `RouteDecision` 字段 | 类型      | 说明               |
|----------------------|-----------|--------------------|
| `allowed`            | `boolean` | 是否激活当前条件边 |
| `reason`             | `String`  | 可选的业务判断原因 |

通过 `RouteDecision.allow(...)` 或 `RouteDecision.deny(...)` 返回判断。所有空条件边直接激活，所有返回 allow 的条件边也会激活，
所以一个源节点可以同时扇出到多个目标节点。

### WorkflowSearchResult

| 字段             | 类型           | 说明         |
|------------------|----------------|--------------|
| `workflowId`     | `String`       | 工作流 ID    |
| `workflowType`   | `String`       | 类型         |
| `name`           | `String`       | 名称         |
| `description`    | `String`       | 描述         |
| `tags`           | `List<String>` | 标签         |
| `createdAt`      | `String`       | 创建时间     |
| `score`          | `double`       | 相关度评分   |
| `userIntent`     | `String`       | 匹配的意图   |
| `relatedPreflow` | `String`       | 关联 preflow |
| `tasksSummary`   | `String`       | 任务摘要     |

---

## 扩展 URI 常量

| 扩展            | URI                                                                                       |
|-----------------|-------------------------------------------------------------------------------------------|
| Task-T          | `https://projects.tmforum.org/a2aproject/telecommunication/extensions/Task-T/v1`          |
| Negotiation-T   | `https://projects.tmforum.org/a2aproject/telecommunication/extensions/Negotiation-T/v1`   |
| Authorization-T | `https://projects.tmforum.org/a2aproject/telecommunication/extensions/Authorization-T/v1` |
| Notification-T  | `https://projects.tmforum.org/a2aproject/telecommunication/extensions/Notification-T/v1`  |

规范协商 metadata 使用 `templateUri` 和 `negotiationContext`。后者携带
`{id, round, maxRounds, performative}`，引擎解析协商消息时必须存在。引擎不会向线上报文添加私有协商状态键。

---

## 线程安全

- 默认引擎客户端可并发执行任务；工作流为每次调用绑定独立协商策略和事件回调，不改写客户端默认回调。
- `ControlPoint` 实现若在多工作流并发执行中使用，需自行保证线程安全。
- `EventCallback.onEvent` 从多个线程调用（主线程 + SSE 工作线程），需要时使用同步。

## 错误处理

- 顶层标准 A2A 错误信封通过 `RemoteA2AErrorException` 保留；`findIn(Throwable)` 也会投影包装的 SDK 错误。
  工作流任务失败信息为 `a2a.<reason>` 或 `a2a.http.<status>`，详情进入 history / TASK_RESPONSE，不作为业务 outputs。
  引擎节点事件携带 executionId，任务结果事件和 history 携带逻辑 taskId。
  失败传播、并行步骤失败规则和日志职责见 [集成指南](INTEGRATION_GUIDE.md#14-a2a-错误与任务失败)。

- 回调异常／空值／超时明确失败；SDK 内容错误由宿主转换为 BusinessFailure，必要时保留安全的 code/details。
- maxNegotiationExchanges 耗尽或本地 Stop 只结束本地交互，不自动发送 Abort。业务 Send(Abort) 不算任务成功。
- 远端状态和错误与业务输出分开，失败状态消息不成为 outputs，已有部分 artifact 保留。
- 缺失必需认证信息时拒绝发送，不静默匿名访问。
- SDK 流退出／传输错误日志是传输观察，不等同于工作流最终状态；以 ExecutionResult 和远端任务状态判断结果。

---

## spring-boot-starter 模块

`spring-boot-starter` 模块为 A2A **服务端**（非客户端/工作流侧）提供 Spring Boot 自动配置。在 Spring Boot Web 应用中配置
`a2at.server.enabled=true` 后，才会将 A2A SDK 服务端组件注册为 Spring Bean。

同一模块还承载客户端/工作流侧的观测自动装配（见 [WorkflowObservabilityAutoConfiguration](#workflowobservabilityautoconfiguration)）：
配置 `a2at.observability.enabled=true` 后由 starter 启动一个 `ObservabilitySdk`、暴露 `Observability` 并提供
`WorkflowExecutionFactory`。两部分互相独立，互不注册对方 Bean。

### A2AProperties

以 `a2at.server` 为前缀的配置属性：

| 属性                                         | 默认值                     | 说明                                                     |
|----------------------------------------------|----------------------------|----------------------------------------------------------|
| `a2at.server.enabled`                        | `false`                    | 启用 A2A 服务端自动配置                                  |
| `a2at.server.agent-card`                     | `classpath:agentcard.json` | AgentCard JSON 文件路径（支持 classpath: 或 file: 前缀） |
| `a2at.server.path-prefix`                    | `/a2a/json`                | A2A 端点的 URL 路径前缀                                  |
| `a2at.server.slash-action-aliases-enabled`   | `false`                    | 为拒绝冒号路径的网关暴露斜杠动作别名                    |
| `a2at.server.agent-timeout-seconds`          | `900`                      | Agent 执行超时（秒）                                     |
| `a2at.server.consumption-timeout-seconds`    | `960`                      | 消费超时（秒）                                           |
| `a2at.server.reconciliation-timeout-seconds` | `60`                       | 协调等待超时（秒）                                       |
| `a2at.server.executor-core-size`             | `8`                        | 服务端执行器核心线程数                                   |
| `a2at.server.executor-max-size`              | `8`                        | 服务端执行器最大线程数                                   |
| `a2at.server.executor-queue-capacity`        | `100`                      | 服务端执行器有界队列容量                                 |
| `a2at.server.executor-keep-alive-seconds`    | `60`                       | 非核心线程存活时间（秒）                                 |
| `a2at.server.heartbeat-interval-seconds`     | `15`                       | SSE 心跳注释间隔（秒）。防止网关在 Agent 长时间执行期间因空闲超时掐断流式连接。设为 `0` 禁用 |

```yaml
a2at:
  server:
    enabled: true
    agent-card: classpath:agentcard/my_agent.json  # 示意路径，替换为实际文件
    path-prefix: /a2a/json
    slash-action-aliases-enabled: false
    agent-timeout-seconds: 900
    executor-core-size: 8
    executor-max-size: 16
    executor-queue-capacity: 200
    heartbeat-interval-seconds: 15
```

### A2AAutoConfiguration

自动配置以下 Bean（均为 `@ConditionalOnMissingBean`，可覆盖任意一个）：

| Bean                | 类型                          | 用途                                                   |
|---------------------|-------------------------------|--------------------------------------------------------|
| `agentCard`         | `AgentCard`                   | 通过 Jackson 从 `a2at.server.agent-card` 路径加载      |
| `a2aConfigProvider` | `A2AConfigProvider`           | SDK 配置值                                             |
| `taskStore`         | `InMemoryTaskStore`           | 内存任务存储                                           |
| `eventBus`          | `MainEventBus`                | 用于 SSE 流的事件总线                                  |
| `queueManager`      | `InMemoryQueueManager`        | 事件队列管理器                                         |
| `pushStore`         | `PushNotificationConfigStore` | 推送通知配置存储                                       |
| `agentExecutorPool` | `ExecutorService`             | 智能体执行线程池（8 线程，守护线程）                   |
| `eventBusProcessor` | `MainEventBusProcessor`       | 事件总线处理器                                         |
| `requestHandler`    | `RequestHandler`              | 默认请求处理器；存在 `TaskAuthorizationProvider` Bean 时自动启用操作级鉴权 |
| `restHandler`       | `RestHandler`                 | REST 协议处理器                                        |
| `a2aController`     | `A2AController`               | 消息和任务端点的 Spring MVC 控制器                    |
| `a2aSlashActionAliasController` | `A2ASlashActionAliasController` | 可选的斜杠动作别名公共控制器                    |

### WorkflowObservabilityAutoConfiguration

当 `a2at.observability.enabled=true` 且 classpath 存在 `ObservabilitySdk` 时启用。所有 Bean 均为 `@ConditionalOnMissingBean`，宿主可自行覆盖：

| 属性 | 默认值 | 说明 |
|------|--------|------|
| `a2at.observability.enabled` | `false` | 启用自动工作流与步骤观测 |
| `a2at.observability.service-name` | `workflow-engine` | 传给 `ObservabilitySdk.start(...)` 的服务名 |

| Bean | 类型 | 用途 |
|------|------|------|
| `observabilitySdk` | `ObservabilitySdk` | 整个应用启动一次，关闭时释放 |
| `observability` | `Observability` | `sdk.observe()`，注入引擎 |
| `workflowExecutionFactory` | `WorkflowExecutionFactory` | 构建已携带观测能力的 `ExecutePsop` Builder |

`A2AAutoConfiguration` 与 `WorkflowObservabilityAutoConfiguration` 均注册在 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`。

### 服务端请求鉴权（TaskAuthorizationProvider）

宿主声明一个 `TaskAuthorizationProvider` Bean（`@Component` 或 `@Bean`），即可在每个 A2A 操作进入
智能体执行器**之前**注入业务校验（调用方身份、请求合法性等）：

```java
@Component
public class WorkbenchRequestGuard implements TaskAuthorizationProvider {
  @Override
  public boolean checkCreate(ServerCallContext ctx, TaskOperation op) throws A2AError {
    // message:send / message:stream（新任务创建）走这里
    return ctx.getUser().isAuthenticated();   // 返回 false 或抛 A2AError 即拒绝
  }
  @Override public boolean checkRead(ServerCallContext ctx, String taskId, TaskOperation op) { ... }
  @Override public boolean checkWrite(ServerCallContext ctx, String taskId, TaskOperation op) { ... }
  @Override public boolean isTaskRecorded(String taskId) { ... }
  @Override public void recordOwnership(ServerCallContext ctx, String taskId, TaskOperation op) { ... }
}
```

- `checkCreate` 守卫 `message:send` / `message:stream`；`checkRead` 守卫任务查询/列表；
  `checkWrite` 守卫任务取消；`recordOwnership`/`isTaskRecorded` 用于任务归属跟踪。
- `ServerCallContext` 提供 `getUser()`（认证用户）、`getRequestedExtensions()`（A2A-Extensions 请求头）
  和 `getState()`（传输状态）。
- 拒绝以标准 A2A 错误信封返回调用方（`checkCreate` 返回 false 时为任务不存在错误；
  抛出更具体的 `A2AError` 子类可携带自定义原因）。
- 未声明该 Bean 时行为与之前完全一致（不装配鉴权装饰器）。

### A2AController

暴露 A2A REST 端点的 Spring MVC 控制器：

- `POST {path-prefix}/message:send` — 阻塞式发送
- `POST {path-prefix}/message:stream` — SSE 流式
- `GET {path-prefix}/tasks/{id}` — 查询任务
- `GET {path-prefix}/tasks` — 按可选条件分页查询任务
- `POST {path-prefix}/tasks/{id}:cancel` — 取消任务
- `POST {path-prefix}/tasks/{id}:subscribe` — 通过 SSE 订阅任务更新

冒号形式是 A2A HTTP+JSON 标准端点，始终启用。配置
`a2at.server.slash-action-aliases-enabled=true` 后，starter 还会暴露以下兼容别名；它们委托给同一个控制器，
认证、请求体、响应、错误、流式处理和生命周期行为完全相同：

- `POST {path-prefix}/message/send`
- `POST {path-prefix}/message/stream`
- `POST {path-prefix}/tasks/{id}/cancel`
- `POST {path-prefix}/tasks/{id}/subscribe`

优先在 API 网关把公开的斜杠路径重写到后端标准冒号路径；只有网关不能重写后端路径时才开启别名。
别名不会改变 AgentCard 结构，也不会让 A2A Java REST 客户端的操作后缀变成可配置项。

HTTP+JSON 响应使用 `application/a2a+json`，成功建立的流式响应使用 `text/event-stream`。连接结束时，控制器会取消
Publisher 订阅并通知 SDK 停止事件消费，避免服务端轮询继续占用资源。

### 用法

合作方只需提供 `AgentExecutor` 实现：

```java
@Component
public class MyAgentExecutor implements AgentExecutor {
    @Override
    public void execute(RequestContext context, AgentEmitter emitter) throws A2AError {
        // business logic, then emit progress and the final result:
        emitter.updateStatus(TaskState.WORKING, statusMessage);
        emitter.addArtifact(List.of(new TextPart("result text")));
    }
}
```

其余 Bean（AgentCard、RequestHandler、RestHandler、A2AController 等）均自动配置。
