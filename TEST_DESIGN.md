# 测试设计与覆盖率规范（workflow-engine-sdk-java）

本文件说明本仓库的测试设计原则、覆盖分层、覆盖率门槛、运行方式与测试组织。CI 和代码评审按此执行。
测试是规格的可执行表达；覆盖率只证明代码被执行过，不能单独证明错误提交会被拦截。

## 1. 三条基本要求

1. **用例是规格的可执行表达**：每条用例必须显式写明**输入**、**预期输出**、**断言点**。
2. **禁止弱用例**：只调用不校验（`assertNotNull` 而无内容断言）、只有 `verify(mock)` 而无结果断言、
   只断言"不抛异常"，都不算合格用例。
3. **每条用例必须能拦截一类错误提交**：断言要落在"可被改坏的行为"上——返回值、异常类型与
   消息、事件内容、HTTP 状态映射、资源关闭、日志脱敏结果。如果某处代码被改错而用例
   仍然通过，这条用例就是无效的。

## 2. 用例模板（Javadoc 必须包含）

```java
@Test
void negotiationRoundBudgetIsEnforced() {
  /**
   * TC-ENG-101 | 协商轮次超预算必须终止
   *
   * 输入: 协商上下文 maxRounds=2，远端持续返回 Propose
   * 预期输出: SendMessageResult 终态失败，原因含 "round budget"
   * 断言点: 终态标志 + 失败原因关键字 + 远端任务被取消
   * 防回归: 若轮次校验被删除，本用例失败
   */
}
```

用例编号规则：`TC-ENG-<三位序号>`（ENG = workflow engine）。新增用例在所属模块的测试类中登记，
关键用例可在本文件 §8 的测试组织中补充说明。

## 3. 覆盖分层（每个模块至少覆盖前四层）

| 层次 | 要求 | 示例 |
|---|---|---|
| 正常路径 | 主流程返回预期值 | executePsop 两步 DAG → ExecutionResult 成功且事件序列完整 |
| 边界 | 空值/最小/最大/超长/分页越界/编码 | 协商 0 轮即终态；日志 body 超长截断 |
| 异常 | 非法输入 → 具体异常类型与消息、错误码 | Builder 缺 psop → IllegalArgumentException("psop is required") |
| 状态 | 幂等、重复提交、事务回滚、取消 | 取消后 onFinish 恰好执行一次 |
| 安全 | 脱敏/凭据/证书校验失败 | Authorization 头在协议日志中恒为 *** |
| 并发 | 关键路径竞争与超时 | 并行步骤分发、通知订阅空闲超时 |

## 4. 弱用例 vs 强用例

| 弱（不合格） | 强（合格） | 原因 |
|---|---|---|
| `client.sendTask(...)` 不校验 | 再断言返回的 `SendMessageResult` 终态与远端 task id | 只有读回才能发现信封错误 |
| `assertNotNull(result)` | `assertEquals("task", data.get("event_kind"))` | 非空断言无法发现内容错 |
| `assertThrows(Exception.class, ...)` | `assertThrows(IllegalArgumentException.class, ...)` + 消息断言 | 宽泛异常会掩盖真实缺陷 |
| 只断言 `mock.called` | 断言入参 + 返回 + 调用次数 | 参数错位也能"通过" |
| 断言内部私有属性实现 | 断言对外可观察行为（事件/日志/返回值） | 重构即碎，且拦不住真实错误 |

## 5. 红绿验证与变异测试

- **红绿验证（每次改动必做）**：先让新增或修改的用例在旧代码上失败，再在修复后通过；提交说明中
  记录失败现象与通过结果。无法复现红状态的用例不视为回归保护。
- **变异测试（按季度或大改后执行）**：

  ```bash
  mvn -pl workflow-engine org.pitest:pitest-maven:mutationCoverage
  ```

  通过标准：关键模块（client 传输、runner 生命周期）的变异体被杀率 ≥80%。未被杀死的变异体说明
  对应用例断言太弱，需补强；**手工变异快检**（把关键判定故意改错，确认相关用例变红）建议在提交前执行。

## 6. 覆盖率门槛与口径

- **门槛**：父 POM 在 `verify` 阶段绑定 `jacoco:check`，对每个模块的 `BUNDLE` 行覆盖率要求
  **LINE COVEREDRATIO ≥ 0.95**（`pom.xml` 的 `jacoco-check` 执行）。分支覆盖率不作为单独门槛，
  但新增测试应覆盖关键分支。
- **排除项**：仅 `**/examples/demo/A2ATProtocolCases*` 不纳入 JaCoCo 分母；它是需要真实端口和凭据的
  live-only 端到端驱动，其业务流程由离线的 `SpnCrossCityE2ETest` 覆盖。除此之外不得通过删减分母、
  排除生产代码或跳过测试来规避门禁。
- **CI 防绕过**：`.github/workflows/ci.yml` 在 `workflow-engine,spring-boot-starter` 与 `samples`
  两个任务中分别运行 `mvn verify`，并断言对应模块产出 `jacoco.exec`。没有执行数据时 `jacoco:check`
  会被跳过，因此缺少 `jacoco.exec` 直接判失败。
- **报告位置**：`<module>/target/site/jacoco/index.html` 与 `jacoco.xml`；CI 上传
  `<module>/target/surefire-reports/`。
- **覆盖范围**：`workflow-engine`、`spring-boot-starter`、`samples` 各自按模块门禁执行；`samples`
  的 E2E 测试计入 `samples` 模块覆盖率，没有"不计入"的例外。

## 7. 本地运行

需要 JDK 17+、Maven 3.6+；在仓库根目录执行：

```bash
# 全 reactor 验证（含各模块 95% 行覆盖门禁）
mvn -B clean verify

# 仅核心模块
mvn -B -pl workflow-engine,spring-boot-starter -am verify

# 仅 samples（含直接样例门禁）
mvn -B -pl samples -am verify

# 单个测试类
mvn -B -pl workflow-engine -am test -Dtest=ProtocolLoggerTest

# 生成某模块的 JaCoCo 报告
mvn -B -pl workflow-engine test jacoco:report
```

测试不依赖真实 LLM Key、生产端点和外网；需要外部服务的场景使用受控 fixture 或离线 stub。
live-only 的 `A2ATProtocolCases` 只在具备授权环境的验收中运行，不计入覆盖率门禁。`mvn clean verify`
会同时构建 `samples`，因此样例失败同样阻断发布。

## 8. 测试组织

| 模块 | 位置 | 重点 |
|---|---|---|
| `workflow-engine` | `workflow-engine/src/test/java/dev/openan/workflow/engine/` | `client`（传输、认证、TLS、协议日志）、`core`（DAG、调度、路由、失败映射）、`model`、`registry`（`LoadPsop`、`RegistryClient`、`CenterExecutionReporting`）、`runner`（`ExecutePsop`、`ExecutionReporter`、`ContentCapture`）、`observability`（`WorkflowObservability`）、`util`（脱敏） |
| `spring-boot-starter` | `spring-boot-starter/src/test/java/dev/openan/workflow/engine/spring/` | `A2AAutoConfiguration`、`A2AController`、`A2AProperties`、`WorkflowObservabilityAutoConfiguration` 等的自动装配与 HTTP 绑定 |
| `samples` | `samples/src/test/java/dev/openan/workflow/engine/examples/` | `HostQuickStartTest`、`SpringSpnDemoE2ETest`、回放与通知生命周期等离线场景 |

文档与示例的可执行性同样纳入回归：

- `DocumentedCallbackExampleTest` 编译 `BUSINESS_CALLBACKS.md` 中列出的关键回调示例。
- `HostQuickStartTest` 执行最小宿主流程；`samples` 的 E2E 测试覆盖中心检索、PSOP 加载、执行上报、
  通知生命周期与本地汇总。

## 9. 覆盖率快照与评审清单

当前测试数量、行覆盖率与各模块门禁结果以 `mvn -B clean verify` 输出和 CI 上传的报告为准；
本文件不固化会随每次合并变化的逐批次数字。提交评审时确认：

- [ ] 新增或修复的行为有会在旧代码上失败的用例（红绿验证）。
- [ ] 断言覆盖返回值、异常、事件/HTTP 映射、资源关闭与日志脱敏，而非只覆盖调用路径。
- [ ] `mvn -B clean verify` 通过，每个模块行覆盖率 ≥95%，`jacoco.exec` 存在。
- [ ] 未新增真实凭据、内网地址、个人环境路径或对外网的测试依赖。
- [ ] 文档中的命令与示例保持可执行；变更对外 API/配置时同步更新对应文档。
- [ ] 不可达防御分支通过代码注释或经评审的 JaCoCo 排除说明处理，不随意扩大排除范围。

## 10. 已知缺陷与守卫用例

下表记录测试已经捕获、但实现侧尚未关闭的已知问题。相关守卫用例在缺陷修复前断言当前行为，修复后应改为断言正确行为。

| 编号 | 位置 | 现象 | 当前状态与后续动作 |
|---|---|---|---|
| DEFECT-ENG-1 | `DefaultA2AJavaClientRuntime.getTask/listTasks/cancelTask` | 只包装 `A2AClientException`；SDK 抛出的原生 `RuntimeException`（例如 `ListTasksParams` 的 tenant 为 null 时）会直接传给宿主 | 待维护者决策：统一包装，或在宿主接口上明确透传语义；当前用例只覆盖 `A2AClientException` 路径 |
| DEFECT-ENG-2 | `AgentCardJacksonModule$SecuritySchemeDeserializer` oauth2 分支 | `new OAuth2SecurityScheme(null, …)` 传入 `flows=null` 被 SDK 拒绝，`oauth2SecurityScheme` 反序列化当前必然失败 | 由 `AgentCardJacksonModuleDeserializationTest` 的 TC-ENG-109 守卫；修复后改为断言成功解析并校验字段 |

Mockito 只保留给 sealed SDK `Client` 等手写 fake 无法到达的错误路径；使用 Mockito 的用例仍须对入参与返回结果做强断言。

2026-11-23 至 2026-11-26 的覆盖率批次流水账与逐行不可达分支清单不再在本文件维护，历史内容见 git 历史中的旧版 `TEST_DESIGN.md`。
