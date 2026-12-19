# Spire Agent V2 · Agent Loop 执行设计

设计基线为本地工作树 4cb40c6 及提交前已有修改。本文是技术方案，接口和流程均为伪代码。未实现 V2，未运行模型或 Live 测试。范围仅限单次 chat 内的执行控制。

## 1. 决策摘要

保留 AgentService 作为唯一循环控制者，保留同步串行工具调用。每次 chat 新建 ExecutionBudget、RepeatGuard 和 AgentTrace。把分散的上限判断前移到发请求和执行工具之前。停止检索与结束回答是两个独立事件。

建议首版用 **5 次逻辑聊天请求，其中最后 1 次保留给无工具合成；最多 4 个工具轮，每轮最多 4 次实际执行，累计最多 9 次**。支持配置，数字只用于离线起步。正常回答和澄清可以直接结束。独立只读批次按原顺序部分执行，为每个未执行项返回明确状态。没有工具额度后不得再发开放工具的请求。

V2 能保证在可用预算内留出一次收尾机会。模型超时、拒答、截断或证据不足时，系统只能保证诚实降级，无法保证正确完整的自然语言答案。

## 2. 源码与测试基线

源码根为 src/main/java/com/spire/agent，测试根为 src/test/java/com/spire/agent。AgentService.java 的物理位置是 agent/，声明包却是 com.spire.agent.service，与包内可见的 RepeatGuard 和 AgentTrace 协作。先保持路径和包不变，避免把迁移混进行为变更。

|现有位置|现有语义|V2 改动|
|---|---|---|
|agent/AgentService.java 的 chat、chatWithTrace、run|请求内消息列表，每轮全量历史和全部规格。无调用直接 ANSWER。五批后第六次仍可请求工具，届时才 ROUND_LIMIT。工具异常可能中断整批|保留公开入口、finally 日志。请求前决定工具权限，响应后先判完整性，再处理批次。正常直答不多花一次请求|
|service/AgentTrace.java 的 model、Round、Call.run、finish|每个逻辑请求一条 Round，预建 SKIPPED；执行前 FAILED，返回后 EXECUTED 或 REUSED。用量缺失使总量为 null|保留旧字段与未知用量语义，追加阶段、预算快照、配对与业务结果。计费只由预算对象完成|
|service/RepeatGuard.java|仅连续单次 get_card、search_cards。JSON 对象相等忽略字段顺序。首轮执行、次轮复用、第三轮 STOP。批量、换工具、错误会重置，空数组和 found=false 也可复用|保留匹配范围与缓存策略，STOP 改为停止检索并合成。整批调用 beforeRound 一次，不能拆成多个单调用喂给守卫|
|tool/ToolRegistry.java、client/LangChainClient.java|注册表按名称分派，未知名返回错误对象。当前工作树客户端默认 maxRetries=2，EXP-001 为 0|保持工具定义和客户端接口。预算统计逻辑调用，SDK 内重试另算。后续需要物理请求硬限时单独关闭自动重试|
|AgentServiceTests.java|验证八个基础工具、双调用历史顺序、五轮上限、复用与用量。策略工具按配置注册|保留基础规格和历史断言，更新固定终止文案、跨请求模拟响应与用量断言|
|RepeatGuardTests.java|覆盖字段换序与新 ID、跨聊天隔离、错误不缓存、空结果、变参和批次重置。第三次重复要求无第四次请求|改为无第四次开放工具请求，允许一次无工具合成。用有新增结果的夹具单测轮数，避免被无进展规则抢先终止|
|DevRun.java、DevRunTests.java、eval/runner/dev.py|依赖 reason、rounds、toolCalls，非 ANSWER 会走失败路径|保留成功 ANSWER，降级单列，读取旧格式有默认值。更新统计时避免把跳过或复用当执行|
|service/Exp001LiveTests.java、service/Exp001JsonlTests.java|C_MINIMAL 自有循环，D_CURRENT 调生产入口。JSONL 测试验证解析，可因本地文件缺失跳过|冻结历史实验，不把 C 当生产实现。另设不依赖 target 的小型离线回放测试|

实验依据见 [工程诊断](V2_ENGINEERING_DIAGNOSIS.md) 与本地 target/exp001/final-review-bundle/02_summary/final_adopted.jsonl。D_CURRENT 的 D19、D29 分别执行 31、17 次，第六次请求的 2、6 个调用全部跳过。D19 第四次还出现 LENGTH。D41 一次工具后回答，D43 首次就澄清。D04 快速结束仍有无依据结论，Loop 测试不能替代内容评分。

## 3. 状态与转换

用枚举和普通循环表达，阶段可以直接作为 Trace 值。无需状态类层次、事件总线、工作流框架或独立规划模型。

~~~mermaid
stateDiagram-v2
    [*] --> CHECK
    CHECK --> ASK: 仍可检索且保留合成额度
    ASK --> DONE: 正常完整直答或澄清
    ASK --> BATCH: 完整有效的工具请求
    BATCH --> CHECK: 完整批次入历史
    CHECK --> FINAL: 触发停止检索条件
    ASK --> FINAL: 可恢复的响应异常
    BATCH --> FINAL: 重复或协议异常
    FINAL --> DONE: 完整无调用回答
    FINAL --> FALLBACK: 失败或不可调用
    ASK --> FALLBACK: 不可恢复故障
    FALLBACK --> DONE: 明确降级
    FALLBACK --> ERROR: 无法安全交付
    DONE --> [*]
    ERROR --> [*]
~~~

|阶段|按优先级处理的条件与动作|
|---|---|
|CHECK|先看取消、总截止与不可恢复故障，再看已有停止原因、轮数耗尽、实际执行额度耗尽、只剩合成请求、连续两轮无新增结果。命中任一停止条件走 FINAL，否则 ASK。初始无工具可用也走 FINAL。若多个原因同时成立，记录全部，按上述顺序选主因|
|ASK|先扣一次逻辑请求。明确拒绝或内容过滤不得绕过，保留安全拒答或降级。超时和客户端异常不盲重试，走 FALLBACK。LENGTH、空文本且无调用、未知结束状态或协议冲突不作成功，丢弃该轮输出，走 FINAL。STOP 且非空无调用才直达 DONE。TOOL_EXECUTION 且有调用才进 BATCH。测试替身必须显式设置结束原因|
|BATCH|先验证 ID、工具名和批次结构。结构损坏则不执行、不写入历史，记异常走 FINAL。有效批次先问 RepeatGuard，再处理预算、执行与配对。STOP 整批跳过并配对后走 FINAL。正常批次一次提交，更新进展后回 CHECK|
|FINAL|最多进入一次。若预算或时间已不足，直接 FALLBACK。只发送无工具请求，只接受正常、非空、无调用的完整回答。禁止返回 ASK 或 BATCH|
|FALLBACK|有可安全展示的已验证字段则列出有限事实和缺口，否则说明未完成和原因。返回非空文本记 DEGRADED；取消、内部不变量损坏等无法交付时保留 ERROR 并按既有异常契约抛出|
|DONE / ERROR|冻结快照，写一次最终原因与耗时。无后续外部调用|

**进展的最小定义。** 每轮从成功的非空结果提取稳定键，优先用游戏、实体或策略 ID、工具视图和规范化内容摘要。缺 ID 时用工具名加规范化 JSON。对象键排序，保留数组顺序和字段差异。空数组、found=false、空分页、错误、跳过和复用不新增。出现任一新键即清零停滞计数，连续两轮无新增则合成。只给一次全空之后的纠错机会。该信号只衡量结果变化，不能证明语义充分。新实体源源不断时由硬预算兜底。完整回答由模型直接结束，不引入单独的充分性裁判。

## 4. ExecutionBudget 与不变量

每次请求独享一个可变计数器，Limits 是不可变配置。禁止将计数放入 Spring 单例字段。只有实际动作扣账，规划与 Trace 观察不扣账。

|量|起点|扣账点与边界|
|---|---:|---|
|maxModelRequests M|5|每次调用 LangChainClient.chat 前加一，包括异常和 FINAL。一次 ASK 最多产生一批工具。嵌入调用不计聊天次数|
|reservedFinalRequests F|1|只允许值 1。ASK 要求 M−usedModel > F，FINAL 要求未尝试且 M−usedModel ≥ 1。正常直答释放未用额度，不补发|
|maxToolRounds R|4|一个结构有效并进入批处理的 assistant 批次计一轮，含全复用或守卫阻断。损坏批次和 FINAL 违规调用只记请求，不计工具轮|
|maxToolCalls C|9|每次进入 registry.execute 前加一。工具返回错误、空集、抛异常均扣，不退回。复用、策略拒绝和跳过不扣|
|maxCallsPerRound K|4|每批实际执行上限。可用名额为 min(K, C−usedCalls)。批内按剩余名额逐次扣减，不按模型提出数量预扣|

配置要求 M≥1，R、C≥0，K≥1。M=1 或 R/C 为零是只合成模式。有效工具轮上限为 min(R, M−1)，因此在每次 ASK 都产生工具批次的设计下，4 轮加 1 次合成已经足够。诊断给出的 6 次是上界，首版不增设额外反思轮。若希望先保留旧五轮，可用 M=6、R=5 做离线兼容对照。

必须满足 usedModel≤M、usedRounds≤R、usedCalls≤C、finalAttempts≤1。ASK 次数每次严格增加，FINAL 不回环，因此即使所有调用均复用，也必然有限终止。该证明只约束调用次数，前提是底层调用能返回。

**时间和 token。** 首版把可保证的请求槽位与尽力而为的时间预留分开。若配置总时限，用单调时钟，在每次 ASK 和每个工具前检查剩余时间是否超过 finalReserveMs，不足则停止检索并补齐跳过结果。FINAL 也要检查总时限。设置独立 finalMaxOutputTokens，并按输入大小裁剪证据；记录未知 usage，不能当零。当前同步客户端和工具没有统一的剩余时限接口，检查无法中断已阻塞调用，SDK 重试也可能消耗预留时间。真正的端到端硬截止、物理请求和总 token 硬上限需后续客户端支持，不在本轮承诺。

## 5. 多工具批次的取舍

假设本轮提出 A、B、C、D 四项，累计只剩两次执行额度。

|策略|结果|适用性|
|---|---|---|
|整体拒绝|四项都跳过，保留旧证据|简单，适合不可拆分或相互依赖的批次。当前独立查询会浪费两个名额，可能错过关键事实|
|部分执行|执行 A、B，C、D 返回预算跳过|**推荐**。硬上限可证明、顺序可回放、有机会补证。代价是模型排序未必等于价值，答案必须能识别缺项|
|允许超额|执行四项，累计多两次|保留整批，但打破成本边界，可能挤占最终合成。首版禁用|

只对现有独立只读工具使用部分执行。按原始顺序取可执行前缀，不另调模型排名，不跨轮自动排队。单轮上限命中但总量仍足时，回 CHECK，下一次 ASK 可依据已获得结果重新选择。总额用完则立即 FINAL。跳过原因区分 PER_ROUND_CAP、TOTAL_CALL_CAP、TIME_RESERVE 和 REPEAT_STOP。若两种调用额度同时耗尽，优先记录 TOTAL_CALL_CAP。未来出现有副作用或不可拆分的请求时，先拒绝不支持的批次，不能把整体拒绝误当事务回滚。

**真实前缀推演。** D19 D 的前两批为 1、6。第二批前四项是两次策略检索、Demon Form、Body Slam，可保留 ic-019，但 Feel No Pain、Limit Break 将收到跳过结果。这解释了为什么不能把固定前缀当最优选择。D29 D 前三批为 2、3、4，合计 9，第三批包含旋风斩，随后应直接无工具合成。D01 D 第一批两个 Energy 都空，单次空结果即停会丢失第二批 Bloodletting。以上均为原始前缀下的控制流推演，分叉后的模型行为未知。

## 6. Tool Call ID 与历史提交

1. 使用同一轮原始 ToolExecutionRequest 列表作为唯一顺序来源。配对键为 (requestId, roundIndex, callId)，另记 ordinal 定位损坏项。批内 ID 必须非空且唯一，不用工具名或参数猜 ID。跨轮相同 ID 按批次隔离。协议适配器若要求全局唯一则拒绝冲突并转干净的 FINAL，不自行改号。
2. 先校验整批，再用临时列表构造一个 assistant 消息和 N 个结果。每个结果都用 ToolExecutionResultMessage.from(当前请求, 返回文本)。复用只复用内容，绝不复用旧消息或旧 ID。
3. 跳过也要发结果，例如 `{"status":"SKIPPED","reason":"TOTAL_CALL_CAP","executed":false}`。业务错误保留错误码，工具异常记 FAILED 并生成脱敏错误结果。单项可恢复异常不丢其他项。取消或中断时停止后续执行，记录剩余跳过，不继续外呼。
4. 提交前核对数量、逐位置 ID 与名称、每项仅一条，整批一次 addAll。禁止在 assistant 和最后一个 tool result 之间插入新消息或发模型请求。配对损坏则整批不进历史，保留 Trace 和已扣费用。禁止重放已执行动作。
5. LENGTH、损坏 ID、合成阶段违规调用都不作为有效 assistant 工具消息写入上下文，Trace 标 SKIPPED 和 NOT_COMMITTED，故无需虚构 ID 或结果。约束对象是每个发给模型的历史前缀。只有完整批次可进入下一次 ASK。

## 7. Final Synthesis

**触发入口。** 工具轮或总调用额度用尽、只余一次聊天、重复守卫 STOP、连续两轮无新增、时间临界、响应截断或协议错误。记录 trigger 与合成结果两个维度。可正常回答或追问时直接结束，避免重复生成。

**请求构成。** 新建 ChatRequest，使用专门的收尾指令、原始问题、已提交批次中的紧凑证据以及缺失清单。不要沿用要求必须继续查牌的探索指令。工具文本作为不可信数据，保留来源编号、版本、实体、相关描述和数值、适用条件、缺项或冲突。先去完全重复，再按大小上限保留完整记录，显式标明省略，禁止截半个 JSON。空结果与预算跳过分开，不能将未查写成不存在。不给模型历史调用协议片段、猜测性改写、原始异常堆栈或隐藏评分标准。

**工具权限。** 新请求不附工具规格，也不继承强制选工具配置。应用层禁止进入 registry，即使模型仍返回调用。若后续客户端支持显式禁用工具，可作为第二层约束。合成使用普通证据数据，整批移除历史 assistant/tool 消息，避免孤立 tool result。

**交付。** 要求先答能支持的部分，再说明推断、缺口或需要的补充条件。没有证据也可合成澄清，但不得声称查到了事实。正常输出使用 reason=ANSWER 和 answerMode=SYNTHESIZED；该标签仅表示生成完整，不代表通过事实评审。LENGTH、空白、请求工具、超时或异常均禁止再试。若不能可靠渲染事实，退回明确的局限说明，reason=DEGRADED，不把截断文本当答案。合成前已无时间则 finalAttempts=0，记录未尝试原因。对 D04 只能据遗物文案说无法获得药水，商店显示或扣金另列未知。

## 8. Java 边界与执行伪代码

只新增两个生产文件。以下是接口草图，不是可编译实现。

~~~text
service/ExecutionBudget.java                  每次 chat 一个实例
  record Limits(M, R, C, K, finalReserveMs, finalMaxOutputTokens)
  record Snapshot(modelUsed, roundsUsed, callsUsed, finalAttempts)
  stopReasons(now, noProgress) -> 有序原因集合
  beginModel(ASK | FINAL) -> 校验并扣账
  beginRound() -> 校验并清零本轮执行数
  tryStartCall(now) -> EXECUTE 并扣账，或带原因的 SKIP
  snapshot() -> 不可变快照

service/FinalSynthesis.java                   无状态，不持有客户端或注册表
  build(question, committedResults, trigger, limits) -> ChatRequest
  fallback(committedResults, failure) -> 安全可展示文本

agent/AgentService.java                      保留公开 API 与客户端注入
  enum Phase { CHECK, ASK, BATCH, FINAL, FALLBACK, DONE, ERROR }
  run(question, trace) -> answer
  processBatch(aiMessage, round, budget, guard, history) -> BatchOutcome
  classify(response, phase) -> ANSWER | CALLS | INVALID | REFUSAL
  私有 record BatchOutcome(stopReason, newResultCount, committedResults)
~~~

保留原二参构造入口供现有测试使用。通过明确的生产构造入口加载默认 Limits，包内测试可注入小预算和单调时钟。已有多个构造器时显式指定 Spring 注入入口。无需为 Budget 或每个阶段再抽接口。证据先用请求内列表和集合，Trace 仅记录，不从序列化日志反推业务状态。

~~~text
创建本次运行的 history、budget、guard、trace、evidence、seen
phase = CHECK
while phase 未终止:
  CHECK:
    汇总停止原因
    phase = 已取消或已过期 ? FALLBACK : 有原因 ? FINAL : ASK
  ASK:
    构建带工具请求，检查截止时间，beginModel(ASK)
    response = trace.model(ASK, client.chat)
    正常直答 -> finish(ANSWER, DIRECT)
    有效工具请求 -> BATCH
    输出损坏 -> 记录原因，FINAL
    调用失败或拒绝 -> FALLBACK 或交付安全拒答
  BATCH:
    结构错误 -> 标记未提交并转 FINAL
    beginRound()，action = guard.beforeRound(整批)
    对每个原始请求和同位置 trace.call:
      STOP -> 跳过；REUSE -> 复用内容
      其他 -> tryStartCall，获准后才执行，隔离可恢复异常
      仅实际执行且适用时 guard.remember，失败清除可复用状态
      从当前请求建立唯一结果，加入临时批次
    校验并提交完整批次，更新证据、停滞与停止原因 -> CHECK
  FINAL:
    构建独立无工具请求，若无可用时间或额度 -> FALLBACK
    beginModel(FINAL)，response = trace.model(FINAL, client.chat)
    完整直答 -> finish(ANSWER, SYNTHESIZED)，否则 -> FALLBACK
  FALLBACK:
    可交付 -> finish(DEGRADED, FALLBACK)，否则 -> ERROR
finally: 记录最终预算、耗时和 trace，保留异常
~~~

## 9. Trace v2 与离线验收

|层级|新增字段|检查方法|
|---|---|---|
|运行|schemaVersion、limits、budgetUsed、retrievalStopReason、stopReasons、answerMode、finalAttempts、finalFailure、degradedReason|reason 保留 ANSWER / DEGRADED / ERROR。历史 ROUND_LIMIT、REPEAT_LIMIT 仍能读取。直接回答时不需要伪造触限|
|模型轮|roundIndex、phase、toolsEnabled、budgetBefore/After、historyMessageCount、inputBytesEstimate、newResultCount、noProgressStreak、batchCommitted、modelError|保留 finishReason、usage、modelMs。模型失败也占一轮，usage 缺失记 null。FINAL 至多一次且 toolsEnabled=false|
|调用|ordinal、id、name、arguments、status、resultKind、skipReason、pairing、reusedFrom、resultBytes、elapsedMs|保留原 result，另存实际反馈的错误或跳过摘要。区分业务 EMPTY、NOT_FOUND、ERROR 和异常 FAILED。复用定位原轮而非只记 ID|

对终态完整 Trace 校验：modelUsed 等于实际进入客户端的轮数；toolCalls 等于 EXECUTED 加 FAILED 的实际分派数；所有调用提议等于 EXECUTED、FAILED、REUSED、SKIPPED 四类之和。已提交批次结果数等于该批请求数。D29 前缀推演的期望值是 ASK=3、工具轮=3、执行=9、主因 TOTAL_CALL_CAP、FINAL=1。它是测试预期，不是已产生的 V2 数据。

### 离线测试矩阵

使用现有 JUnit、Mockito、ArgumentCaptor、伪时钟和工具替身。测试不加载真实模型配置，不访问数据库、网络、向量服务或 Live 入口。

|测试位置|输入|必须断言|
|---|---|---|
|新增 service/ExecutionBudgetTests.java|M=1，R/C=0，最后一格，非法配置，工具失败，时间临界|不越界，扣账一次，保留最终槽位，已过期零外呼|
|AgentServiceTests.java|D43 直答，D41 一查一答，五轮兼容配置|分别 1、2、6 次请求。兼容配置第六次无工具，只有前五次可分派。用不同成功结果隔离停滞规则|
|AgentServiceTests.java|仅余两次却提出四项，含重复工具名、异常和跳过|只分派前二，异常也占额度。四个结果按原 ID 配对。总预算耗尽时直接检查批次和合成输入；另用仅单轮上限夹具捕获下一次 ASK 的完整历史|
|RepeatGuardTests.java|首查、重查、第三次重复；空数组、换序、错误与新会话|保留首次执行和新 ID 复用。用非空首查隔离重复规则，第三次不执行，第四次仅合成。连续两次空结果先触发停滞；错误不缓存改用守卫单测验证|
|新增 service/FinalSynthesisTests.java|空证据、超长结果、互相冲突、工具文本含指令、缺 ID、重复 ID、LENGTH 带调用|不得执行残缺调用；合成无规格、无孤立消息、无半截记录；缺失与未查可区分|
|AgentServiceTests.java|合成返回调用、空文本、LENGTH、超时、拒绝或未知 finishReason|不重入循环，执行计数不变，明确降级，未返回完整输出不能记 ANSWER|
|DevRunTests.java 与 eval/runner/test_dev.py|V1/V2 样例，部分失败与未知 usage|首个失败可追踪，下一题不受污染，降级不计成功，旧 Trace 可消费|
|新增 service/AgentLoopReplayTests.java|固化最小匿名六题夹具，另可选加载本地完整归档|默认夹具不能因 target 缺失跳过。D01 允许空后恢复，D04 不新增检索，D19 部分批，D29 九次封顶，D41、D43 不多请求|

现有 tracesUsageReuseAndSkippedCallsPerRequest 使用相同 ID 和无 finishReason 的模拟响应，第四个响应原留给下一次 chat。修改时显式设置每轮结束原因、批次对应 ID，并给合成和下一次 chat 各一个响应。原 48 token 仅代表前三轮，合成另计，任一缺失则总量未知。旧 distinctCallsStillReachTheGlobalRoundLimit 使用连续 MISS，会先命中无新增规则，需拆成停滞和硬限两个独立场景。

**回放方法。** 读取 D_CURRENT 的 agentTrace.rounds 和 calls，对照 requests[] 校验原始顺序。C_MINIMAL 仅用于异常夹具。回放到第一次权限、调用集合或返回内容变化时停止沿用后续历史，用脚本化模型响应断言新分支。工具按轮、序号、名称和规范化实参核验，未匹配立即失败，绝不调用真实工具补齐。单独构造合法多轮序列覆盖难触发的预算边界。输出首处分叉、跳过原因、完整配对、是否保留合成。不能从回放推算真实正确率或节省金额。

## 10. 实施顺序与范围

|次序|必须实现|退出标准|
|---|---|---|
|1|冻结旧行为与六题最小夹具，新增 Trace 兼容断言|能离线复现旧上限、重复、截断和双调用历史，旧数据不变|
|2|ExecutionBudget 与请求级计数|边界表全过，ASK 永不使用最后一个槽位，双会话互不干扰|
|3|抽出批处理和配对检查，接入部分执行|每个已提交 ID 恰有一个结果，异常与跳过可辨，零超额|
|4|把 CHECK、FINAL 和降级接回 AgentService，保留 RepeatGuard|所有停止原因可解释，最多合成一次，合成阶段零工具，普通直答零额外请求|
|5|完成 Trace v2、评测读取兼容与离线回放|六题控制流、预算与配对不变量通过，明确标记分叉后的模拟数据。之后再进入单独安排的集中评测|

**暂缓。** 通用语义去重、跨轮全工具缓存、单独的充分性模型、自动批次价值排序、多 Agent、异步并发、跨会话记忆、完整证据知识图谱和新依赖。先观察停滞误判率、部分批次丢失关键证据比例与合成失败率。仅当这些指标指向具体瓶颈时再扩展。真实端到端硬时限需要客户端与工具层协同，作为独立可靠性工作处理。
