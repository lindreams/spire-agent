# Spire Agent V2 工程诊断与优化方向决策

> 诊断日期：2026-12-19（只读诊断；未修改生产代码、Prompt、工具定义、知识库、实验数据，未调用真实模型，未运行 Maven Live 实验）
>
> 公开版使用任务摘要。原始归档、开发题集、旧审计与人工记录仅在本地保存。下一步见 [Agent Loop 技术方案](V2_AGENT_LOOP_DESIGN.md)。
>
> 主要证据目录与文件：
> - `target/exp001/final-review-bundle/`（9 份原始 `raw.jsonl`、`final_adopted.jsonl`、审计与代码副本）
> - `src/main/java/com/spire/agent/`、`src/test/java/com/spire/agent/`
> - `<archive>/data/`（`sts1` / `sts2`）
> - `<strategy>/corpus.jsonl`（EXP-001 使用的策略语料，SHA-256 与实验 `policyVersion` 一致）
> - `eval/dev-v1/questions.jsonl`、`rubrics.jsonl`、`docs/agent-loop-audit.md`、`baseline-human-review-sheet.md`
>
> 说明：文末附录 A/B 来自同一归档的逐行回查索引与全部动态工具批次（覆盖 9 份 raw 的 34 条运行行，含原始被替换行与 B8 重试行）；正文统计以 `final_adopted.jsonl` 的 26 条最终采用记录为主，涉及重试证据时单独标注。

## 证据约定

| 标记 | 含义 |
|---|---|
| **F（事实）** | 在源码、数据文件、Trace、实验归档中直接观察到，可给出位置或统计 |
| **I（推断）** | 由多项事实推出，有依据但没有被单条记录直接证明 |
| **U（未知）** | 当前材料不足，不能下结论 |

本报告刻意区分：**样本不足导致“无法判断”** 与 **样本中已经可以确认的工程缺陷**。前者限制横向比较与效果外推，不等于没有证据判断根因。

---

## 1. 当前系统架构

### 1.1 运行时结构

```mermaid
flowchart TD
    U[用户问题] --> C1[GET /api/chat<br/>DashScopeClient]
    U --> C2[GET /api/chat/langchain]
    C1 --> D1[单次 Chat Completions<br/>system + user，无工具循环]
    C2 --> S[AgentService.chat / chatWithTrace]
    S --> P[每次新建 messages<br/>内联 System Prompt + UserMessage]
    P --> L[Agent Loop<br/>MAX_TOOL_ROUNDS=5]
    L --> B[ChatRequest<br/>完整累积 messages + 9 个 ToolSpecification]
    B --> M[LangChainClient → OpenAiChatModel<br/>temperature=0.2]
    M --> X{有 Tool Call?}
    X -->|否| A[trace.finish ANSWER<br/>返回 aiMessage.text]
    X -->|是| G{toolRounds >= 5?}
    G -->|是| RL[trace.finish ROUND_LIMIT<br/>固定提示，不执行本批工具]
    G -->|否| RG[RepeatGuard.beforeRound]
    RG -->|STOP| RP[trace.finish REPEAT_LIMIT]
    RG -->|EXECUTE/REUSE| T[ToolRegistry.execute]
    T --> T1[CardSearchTool / CardDetailTool / CardFilterTool]
    T --> T2[StrategyTool（条件注册）]
    T --> T3[ArchiveTools: relics/potions/monsters/events/keywords]
    T1 --> PG[(PostgreSQL cards + translations)]
    T2 --> VC[(corpus.jsonl + 1024 维向量缓存)]
    T3 --> AD[(spire-archive/data)]
    T --> R[ToolExecutionResultMessage 原样追加]
    R --> L
    A --> TR[AgentTrace INFO 日志 / 调用方返回]
    RL --> TR
    RP --> TR
    M -. TimeoutException / 其他异常 .-> E[chatWithTrace 记录 error 后重新抛出]
    E --> TR
```

对应源码：
- 入口：`src/main/java/com/spire/agent/controller/ChatController.java:24-43`
- 循环与 Prompt：`src/main/java/com/spire/agent/agent/AgentService.java:24-130`
- 模型适配：`src/main/java/com/spire/agent/client/LangChainClient.java:21-42`
- 工具注册与分发：`src/main/java/com/spire/agent/tool/ToolRegistry.java:13-63`
- 重复防护：`src/main/java/com/spire/agent/service/RepeatGuard.java:9-86`
- Trace：`src/main/java/com/spire/agent/service/AgentTrace.java:8-88`

### 1.2 当前关键事实

1. **F** 生产路径 `/api/chat/langchain` 走 `AgentService`；`/api/chat` 是独立的单轮文本调用，不经过 Agent Loop。
2. **F** `AgentService` 每次调用新建 `messages`，没有跨请求会话历史；Prompt 直接内联在 Java 文本块中（`AgentService.java:59-70`）。
3. **F** Agent Loop 完全由模型是否返回 Tool Call 决定继续/结束；Java 只硬性控制“工具执行轮数 ≤ 5”和窄范围连续重复。没有模型请求预算、工具调用总数/单轮上限、耗时预算、token 预算、证据充分性判断或最终合成阶段（`AgentService.java:76-130`）。
4. **F** 第 6 次模型请求在“检查 `toolRounds >= 5`”之前发出（`AgentService.java:86-97`）；如果第 6 次响应仍是 Tool Call，本批工具全部记为 `SKIPPED`，直接返回固定文案 `工具调用轮数达到上限，暂时无法完成回答。`
5. **F** 每次请求都发送完整累积 `messages` 与全部已注册工具 Schema（`AgentService.java:78-85`）；工具返回 JSON 原样追加，没有截断、摘要、证据状态标记或缓存去重（`AgentService.java:115-128`）。同轮多个 Tool Call 串行执行，批内后一个调用无法利用前一个结果纠偏。
6. **F** 当前实际注册 9 个工具：`get_card`、`filter_cards`、`search_cards`、`search_strategy`（仅在 `spire.strategy.corpus` 配置存在时注册，`StrategyTool.java:17`）、`search_relics`、`search_potions`、`search_monsters`、`search_events`、`search_keywords`。EXP-001 header 的 `toolSpecs` 记录了同一组 9 个 Schema，`strategyCorpusConfigured=true`；未配置 corpus 时只有 8 个。
7. **F** 生产 `LangChainClient` 使用 `temperature=0.2`、`maxRetries=2`，未设置显式 timeout、maxOutputTokens 或推理/思考参数（`LangChainClient.java:30-39`）。EXP-001 使用测试侧 `BudgetedClient` 覆写为 `maxRetries=0`、`maxOutputTokens=512`、默认 60s timeout（B8 部分用例改为 120s），并记录请求级 usage 与 `reasoningTokens`（`Exp001LiveTests.java`）；实验批预算默认 86 请求、500,000 序列化输入字节、220,000 输入/50,000 输出 tokens，且有单次 80,000 字节检查，用量在请求后记账、下次请求前检查。**不能把这些实验限制当成生产保障。**
8. **F** `AgentTrace` 记录每轮 `modelMs`、token、`finishReason`、文本与 calls（name/arguments/status/result/elapsedMs），但当前未记录预算使用、停止策略判断、query 归一化键、结果状态分类（OK/EMPTY/ERROR）或响应是否为空文本；工具返回的 JSON 错误（如 `INVALID_ARGUMENT`、`found=false`、`[]`）在状态上仍记为 `EXECUTED`。
9. **F** 当前系统没有对 `finishReason=LENGTH` 的处理：无工具请求直接记为 `ANSWER`，未检查文本完整性；截断答案可能与参数错误出现在同一轮（D19 C/D 的 LENGTH 轮伴随残缺 Tool Call 参数）。

### 1.3 先给结论

当前系统**不是单一原因导致的失败**。EXP-001 已经把问题拆成至少五层，且每层都有独立证据：

1. **Agent 编排层**：没有预算的“请求前拦截”，没有最终合成阶段，`ROUND_LIMIT` 直接让复杂题无答案。
2. **检索/上下文层**：模型在已有足够证据后继续扩搜；`RepeatGuard` 对多调用轮次完全失效；上下文只增不减。
3. **模型调用配置层**：超时与大输出/长推理是 5/26 最终失败的直接原因，且 `maxOutputTokens=512` 并没有约束住 provider 侧 reasoning 长度。
4. **Prompt 与回答契约层**：缺少停止协议、任务型回答结构、证据边界与“未证实即标注未知”的硬约束；D04 出现有工具却比无工具 B 组更自信地过度外推。
5. **工具与数据层**：`get_card` 显示名/ID 混淆、`filter_cards` 跨代 target 枚举、空结果无恢复提示、原始返回过重；同时 D04 所需商店行为、D01 所需能量上限规则、D29 所需对策语料存在真实的“数据不存在或不可达”。

**样本数量不足**主要影响的是“不同变体之间的统计学比较”与“效果能否外推”，不是上述工程缺陷不存在的原因。

---

## 2. EXP-001 审计

### 2.1 归档核对

**F：归档文件**
- `target/exp001/final-review-bundle/01_raw/` 共 9 份 `raw.jsonl`：
  - 原始运行 `exp001-rerun-20261219112859`（17 行）
  - B1 `exp001-b1-d41-cd-20261219120458`
  - B2 `exp001-B2-direct-20261219120710`
  - B3 `exp001-B3-d43-20261219120737`
  - B4 `exp001-B4-d29-20261219120754`
  - B5 `exp001-B5-d01-20261219121014`
  - B6 `exp001-B6-d04-20261219121132`
  - B7 `exp001-B7-d19-20261219121220`
  - B8 `exp001-B8-timeout-retry-20261219121324`
- `02_summary/final_adopted.jsonl` 共 **26** 条最终采用记录；`experiment_matrix.csv` 记录了每条记录的原始行、替换行与 B8 重试行。9 份 raw 共 9 个 header + 34 条运行记录。
- `03_audit/integrity_check.json`：`parseErrors=0`、`duplicateCombos=0`、9 份副本 SHA-256 校验一致；header 中模型 `qwen3.8-flash`、temperature 0.2、数据库版本、语料版本、工具 Schema 一致；`03_audit/sha256_all.txt` 所列文件均匹配。

**F：26 条最终采用记录的分布**

| 题号 | A | B_FULL | B_FIRST2 | C_MINIMAL | D_CURRENT | 合计 |
|---|---:|---:|---:|---:|---:|---:|
| D01 | ANSWER | ANSWER | ANSWER | ROUND_LIMIT | ANSWER | 5 |
| D04 | ERROR(超时) | ANSWER | — | ANSWER | ANSWER | 4 |
| D19 | ANSWER | ERROR(超时) | — | ROUND_LIMIT | ROUND_LIMIT | 4 |
| D29 | ERROR(超时) | ERROR(超时) | ERROR(超时) | ROUND_LIMIT | ROUND_LIMIT | 5 |
| D41 | ANSWER | ANSWER | — | ANSWER | ANSWER | 4 |
| D43 | ANSWER | ANSWER | — | ANSWER | ANSWER | 4 |
| **合计** | 4 ANSWER / 2 ERROR | 4 ANSWER / 2 ERROR | 1 ANSWER / 1 ERROR | 3 ANSWER / 3 ROUND_LIMIT | 4 ANSWER / 2 ROUND_LIMIT | **16 ANSWER / 5 ROUND_LIMIT / 5 ERROR** |

> 注：B_FIRST2 按实验设计仅 D01/D29 有；所以 26 = 6×4 + 2。16 ANSWER 中包含 D19 A 的 `LENGTH` 截断；5 条 ROUND_LIMIT 的“答案”都是固定上限提示，不是正常回答。

**F：成本与调用（来自 `FINAL_REPORT.md` 与 raw 统计）**

| 范围 | 模型请求 | 成功 | 超时 | 序列化输入字节 | Input Tokens | Output Tokens | Reasoning Tokens | 执行工具 | SKIPPED 工具 | 耗时 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 全部 9 次运行 | 88 | 82 | 6 | 1,005,803 | 257,020 | 69,779 | 33,358 | 178 | 27 | 1,182,775 ms（19.71 min） |
| 最终采用 26 条 | 60 | 55 | 5 | 689,642 | 174,745 | 39,558 | 20,049 | 124 | 22 | 756,991 ms（12.62 min） |

补充事实：
- **F** 26 条中 5 条最终失败全部是 `TimeoutException`，没有一条工具异常导致的中断失败；工具调用层没有抛异常记录。执行工具中包括 3 个 `INVALID_ARGUMENT`（D19 D 1 个、D19 C 2 个），Trace 状态仍为 `EXECUTED`。
- **F** 原始运行有 5 条被 `ARCHIVE_UNAVAILABLE` 污染（D01 C/D、D04 C/D、D19 D），最终改用 B5/B6/B7 重跑；D29 C 原始未落盘，D29 C/D 采用 B4。**口径注意**：`FINAL_REPORT.md` 的 84 次是字符串出现口径（历史消息和 Trace 会重复包含结果）；按 `calls[].result` 统计实际为 18 次（D01 C/D 各 4、D04 C/D 各 4、D19 D 2）。不能把 84 当独立调用数。这证明原运行归档读取链路不可用；仅凭 `ARCHIVE_UNAVAILABLE` 无法判定是路径、文件还是格式问题（**U**）。
- **F** B8 是额外重试，不覆盖原始采用记录：D04 A 在 120s 下仍超时；D19 B_FULL 重试在 53.0s 成功但 `finishReason=LENGTH`；D29 A 重试在 82.9s 成功但 `finishReason=LENGTH`（回答中出现未核验的“小蛇/蛇人”），D29 B_FULL 因批级 outputTokens 预算被拒绝（累计 14,335 > 6,000），D29 B_FIRST2 随批次中止未执行。
- **F** 在全部 9 次运行的 88 个模型请求中：50 个请求的 `outputTokens > 512`（最大 8,363）；`finishReason` 分布为 `TOOL_EXECUTION=57`、`STOP=19`、`LENGTH=6`、`None=6`（6 个超时请求）。最终采用记录中的 4 次 `LENGTH` 全在 D19（D19 A；D19 C R4、R5；D19 D R4）。
- **I** 在 44 个同时记录 `outputTokens` 与 `reasoningTokens` 的请求中，`outputTokens - reasoningTokens` 从不为负，且最大值为 514（D19 D_CURRENT R4），大量值落在 100–514 之间；这与“provider 将 reasoning 计入 outputTokens，而请求的 maxOutputTokens=512 只约束非 reasoning 输出”的模式高度一致。**U**：provider 是否严格按此口径计费/截断，需查 DashScope 文档或请求日志确认，本报告不把“二者完全不重叠”当事实。

**F：样本独立性提醒**
26 条记录不是 26 个独立样本：6 道题 × 多个变体，同题同变体只有 1 次运行；原始运行、重跑批次与 B8 重试的时间与预算条件不同；存在 5 条失败、5 条 ROUND_LIMIT，很多变体不是同一条件下的完整配对。**因此不能把 124 次工具调用当作独立样本数，也不能对 A/B/C/D 的差异做统计显著性结论。**

### 2.2 逐题审计（每题 10 问）

> 说明：每题以最终采用的 `D_CURRENT` 为主，同时对其他变体的关键差异做说明。10 个问题的结论列采用 **F / I / U** 标记；部分判断依赖 rubric 的评测侧实现证据（如 D04 的商店实现），这些不属于模型本次工具返回的数据，报告会明确区分。

#### D01 — 能量余额与通常起始值

**采用记录**：A ANSWER（1 请求，0 工具，69/459 tokens，6.0s）；B_FULL ANSWER（1 请求，1567/1427，16.4s）；B_FIRST2 ANSWER（1 请求，561/592，6.0s）；C_MINIMAL `ROUND_LIMIT`（6 请求，10 执行 + 2 skipped，17154/2985，34.7s）；D_CURRENT ANSWER（5 请求，12 执行，15511/3605，35.7s）。

**D_CURRENT 轨迹要点（F）**
- R1：`search_keywords(Energy, STS1)`、`search_keywords(Energy, STS2)` → 均 `[]`。
- R2：`search_relics(Nunchaku/Coffee Dripper, STS1)` 命中；`search_cards(Bloodletting/Adrenaline, STS1)` 命中。
- R3：`search_relics(energy, STS2)`、`search_keywords(energy, STS2)` 空；`search_cards(Energy, STS2)` 命中 `DOUBLE_ENERGY`。
- R4：`search_relics(Ice Cream, STS1)` 命中；`search_keywords(Max, STS2)`、`search_cards(Max Energy, STS2)` 空。
- R5：模型停止并输出答案。12 次执行调用中 6 次返回空；没有 `INVALID_ARGUMENT`；没有异常。
- C_MINIMAL：6 轮后仍请求工具（末轮 2 个 `search_cards` 被 skipped），返回固定 `ROUND_LIMIT` 文案；C 还查了 `Offering`、`Brutality`、`Footprint`、`Coffee`（空）、`Energy` 药水等。

| # | 问题 | 结论 | 证据与说明 |
|---:|---|---|---|
| 1 | 是否正确理解用户问题？ | **部分正确（F/I）** | 问题未指定游戏代际；Prompt 要求“未指定游戏且代际影响答案时先追问”（`AgentService.java:61`）。D/C 未先追问，而是同时检索 STS1/STS2 并在答案中分代回答；理解“能量能否超过上限”主题正确，但没有遵守版本澄清规则。A 无游戏上下文，回答物理/电池式泛论。 |
| 2 | 是否正确选择工具？ | **部分正确（F/I）** | 方向相关：关键词/遗物/卡牌/药水都试过；但没有能按“效果/机制”检索的工具，只能靠猜实体名（`Energy`、`Max Energy`）扩散。C 还查询了 `search_potions(Energy)`、`search_relics(Footprint)` 等低价值实体。 |
| 3 | 工具参数是否正确？ | **正确（F）** | EXP-001 中 D 的 12 次调用参数均通过校验；D 没有参数错误。C 的调用也无 `INVALID_ARGUMENT`。 |
| 4 | 工具是否成功返回？ | **成功（F）** | 全部 `EXECUTED`，无异常、无 `ARCHIVE_UNAVAILABLE`；空结果是正常返回 `[]`。 |
| 5 | 返回数据是否覆盖回答所需信息？ | **不足（F/I）** | 工具返回了 Bloodletting、Adrenaline、Nunchaku、Coffee Dripper、Ice Cream、Double Energy、Energy Surge 等具体效果；但归档 `mechanics.json` 中 ENERGY 只有 `"Not enough Energy."`，`keywords.json` 没有 Energy 条目，`search_keywords(Energy)` 必然为空；没有“是否存在 max energy 上限”的权威规则条目。`Nunchaku` 描述还缺攻击次数（中文“你每打出  张 攻击牌”空缺）。 |
| 6 | 模型是否正确理解并使用结果？ | **部分错误（F）** | D 的方向（本回合可超过基础值、当前余额不同于上限）与 rubric 第 1/2 点方向一致；但答案写 “Your turn start grant is fixed (3 energy). There's no upgrade/relic/power that permanently increases it.”，紧接着自己列出 `Coffee Dripper: Gain [E] at the start of each turn`，与自己的工具证据矛盾。D 还把 `Nunchaku` 的缺失次数填成 “Every 3 attacks played”（工具只返回 “Every time you play Attacks, gain [Energy]”/中文缺数字），属于无依据补数。D 还断言 “nothing in the data I can query raises your maximum energy”，把“未检索到”当成“不存在”。 |
| 7 | 是否出现重复、无效或低价值调用？ | **是（F/I）** | 12 次中 6 次空结果；同一主题在 keywords/relics/cards/potions 与 STS1/STS2 之间扩散；没有 tool+arguments 完全相同的调用，但 R3 的 `search_relics(energy, STS2)`/`search_keywords(energy, STS2)` 与前面的关键词查询语义重复。 |
| 8 | 是否已获得足够证据却继续检索？ | **是（I，置信度中高）** | R2–R3 已拿到 STS1 的 Bloodletting/Adrenaline/Nunchaku/Coffee Dripper/Ice Cream 与 STS2 Double Energy/Energy Surge；对“STS1 回合内可超过 3 能量”的解释已足够，但 R3–R4 仍继续查 STS2 的 energy/max energy 并最终停止。C 则持续到 6 轮仍未收敛。 |
| 9 | 最终回答是否受证据支持？ | **部分受支持（F）** | 具体卡牌/遗物效果有工具依据；但“STS1 回合开始固定 3 且没有遗物永久增加”与 Coffee Dripper 冲突，Nunchaku 次数无依据，“没有 max 上限”没有权威规则条目支持。B_FULL 在只有部分证据时诚实回答“信息不足”，说明 B 组更忠实于证据但未答出 rubric 期望的“可以超过”。 |
| 10 | 问题发生在哪一层？ | **Prompt/编排收敛 + 数据/机制缺口 + 模型证据使用（F/I）** | 工具选择与参数不是主因（参数全对、无异常）；数据缺少明确规则条目；Prompt 的“先追问”未被执行，且没有停止/综合协议；模型有结果却给出内部矛盾与补数结论。 |

**本题结论**：D01 不是“工具执行失败”，而是**没有规则数据 + 模型用检索搜索代替规则推理 + 缺少收敛/证据校验**。A 组脱离游戏语境给出泛泛解释（基本无效）；B 组忠实但信息不足；C 死在轮数；D 给出有质量但含矛盾、补数与过推的答案。该题同时证明“不能简单把 C 的 ROUND_LIMIT 都归因为停止条件”：B/A 都没有工具循环，也不能正确完成 rubric 第 3 点。

#### D04 — Sozu 与商店购药行为

**采用记录**：A ERROR（60s 超时，1 请求，0 usage）；B_FULL ANSWER（1 请求，430/851，9.2s）；C_MINIMAL ANSWER（3 请求，4 工具，8259/1880，20.0s）；D_CURRENT ANSWER（2 请求，2 工具，5122/1597，20.4s）。B8 对 A 以 120s 重试仍超时。

**轨迹要点（F）**
- D R1：`search_relics(Sozu, STS1/en)` 与 `search_relics(Sozu, STS2/en)`，均返回 Sozu 描述 “You can no longer obtain Potions.”；R2 直接回答。
- C 额外查了 `search_keywords(Potion)`（`[]`）与 `search_potions(Potion)`（返回 5 条不相关药水），随后回答。
- B_FULL 只有两条 Sozu 描述（由历史 Trace 注入）并回答“购买行为细节信息不足”。

**回答与 rubric（F）**
- rubric 3 点：① 持 Sozu 时购买被拦拿不到药；② 本版本不扣金币；③ 明确商店仍显示药水不代表能成交，或提到遗物会闪烁提示。评测侧实现证据为 `StorePotion.purchasePotion` 在扣金前直接返回。
- D 回答写 “the shop won't offer potions at all / potion slots are suppressed ... nothing to buy”，并称 “No undo: relics can't be discarded”；仅用工具数据无法证明，且与 rubric 证据（仍显示但不能成交、扣金前拦截）冲突。D 自己最后写 “doesn't document shop-slot behavior explicitly — that part is standard player knowledge”，说明它知道证据缺口但选择用先验补全。C 同样写 “Shops stop stocking potions ... won't be charged gold”。
- B_FULL 明确说只能确定“不能获得药水”，商店显示/扣金/提示信息不足；没有过度声称，但没有给出 rubric 第 2/3 点的实现结论。

| # | 问题 | 结论 | 证据与说明 |
|---:|---|---|---|
| 1 | 是否正确理解用户问题？ | **正确（F）** | D/C/B 都理解为“持有 Sozu 后购买药水会发生什么”。 |
| 2 | 是否正确选择工具？ | **正确/基本正确（F）** | `search_relics(Sozu)` 是唯一相关实体查询；D 正确。C 额外的 `search_keywords(Potion)`/`search_potions(Potion)` 对回答无增量。 |
| 3 | 工具参数是否正确？ | **正确（F）** | 两代 `Sozu` 均命中；无参数错误。 |
| 4 | 工具是否成功返回？ | **成功（F）** | 返回 Sozu 条目；无异常。 |
| 5 | 返回数据是否覆盖回答所需信息？ | **不足（F）** | 遗物工具只返回遗物描述，不含商店 UI、购买流程、扣金时机、提示行为；归档数据也没有商店规则表。Rubric 依赖的是评测侧游戏实现证据，不是模型可检索数据。 |
| 6 | 模型是否正确理解并使用结果？ | **不严谨/过度推断（F）** | D/C 把“不能获得药水”扩张为“商店不再提供/库存不生成/不会扣钱”等具体实现；D 甚至在明知数据未覆盖时以“standard player knowledge”补全。B 的边界处理更忠实于数据。 |
| 7 | 是否出现重复、无效或低价值调用？ | **D 无；C 有 2 次低价值调用（F）** | C 的 `search_keywords(Potion)` 为空，`search_potions(Potion)` 返回 5 条无关药水，未影响后续回答。 |
| 8 | 是否已经获得足够证据，却继续检索？ | **不是本题主要问题（F）** | D 在 1 轮后停止；C 在 2 轮后停止。停止不是失败原因。 |
| 9 | 最终回答是否受到证据支持？ | **部分受支持（F）** | “不能获得药水”受支持；“商店不显示/不提供 slots”“no undo”等不受本次 Trace 支持，且与 rubric 证据冲突。 |
| 10 | 问题发生在哪一层？ | **数据缺口 + 证据边界/回答契约（F/I）；A 的超时属模型调用层（F）** | 工具路由与参数正确；失败主要是模型在缺失实现数据处自信外推。A 超时与题面无关（无工具，仅模型请求），属于推理/延迟问题。 |

**本题结论**：D04 是“**数据不存在，模型却补全**”的典型。它也证明“工具调用成功/少调用”不等于答对；Prompt 中“根据真实数据回答，不得编造”没有阻止模型把外部先验标成答案的一部分。B 组（只有证据、无工具）反而给出更可靠的证据边界，说明问题不在工具数量，而在回答契约与数据覆盖。

#### D19 — 铁甲战士构筑路线

**采用记录**：A ANSWER（1 请求，0 工具，70/995，12.1s，`finishReason=LENGTH`）；B_FULL ERROR（60s 超时；B8 以 120s 重试 53.0s 成功但 `LENGTH`，未采用）；C_MINIMAL `ROUND_LIMIT`（6 请求，24 执行 + 8 skipped，35085/6218，65.2s）；D_CURRENT `ROUND_LIMIT`（6 请求，31 执行 + 2 skipped，28867/4603，55.5s）。

**D_CURRENT 轨迹要点（F）**
- R1：1 次 `search_strategy`（问 “What is a good Ironclad build? Strong archetypes...”，英文对中文语料）→ ic-014、ic-008、ic-044。
- R2：又 2 次 `search_strategy`（结果 ic-014/ic-019/ic-021 与 ic-019/ic-007/ic-008，重复 ic-014/ic-019）+ 4 次 `search_cards`（Demon Form、Body Slam、Feel No Pain、Limit Break）。
- R3：8 次 `search_cards`（Barricade、Fiend Fire、Corruption、Whirlwind、Howling Fist 空、Dark Embrace、Reckless Charge、Burning Pact）。
- R4：10 次 `search_cards`（Twin Strike、Clothesline、Dropkick、Shockwave、Impervious、Feed、Battle Trance、Brutality、Spot Weakness、最后一个 `{"gameCode":"STS1","keyword":"B"}` 缺 locale → `INVALID_ARGUMENT`）；本轮 `finishReason=LENGTH`，输出 1434（reasoning 920）。
- R5：4 次 `search_cards`（Rupture、Bloodletting、Perfected Strike）+ 3 次 `search_relics`（Centennial Puzzle、Charon's Ashes 命中；Brass Colossus 空）。
- R6：2 次 `search_relics`（Red Skull、Brass）被 `SKIPPED` → `ROUND_LIMIT`。
- 6 轮所有 `text` 为空/None，模型从未在工具轮中输出可见草稿或最终回答；第 6 轮仍请求工具。
- C_MINIMAL：1 次 `search_strategy`（ic-016/ic-002/ic-008）+ 3 次 `filter_cards`（Power 14 条、≤1 费 Skill 25 条、≤2 费 Attack 29 条，约 11.6k 字符）+ 20 次 `get_card`，其中 18 次命中、2 次参数错误（`{}` 与 `{"externalId":""}`，均返回 `gameCode 为必填字符串`）；R4 `finishReason=LENGTH`，输出 3858（36.3s）；R6 8 个 `search_relics` 被 skipped。
- A：直接回答给出多条可核对的错误，例如称 Inflame “Strength when you take damage”（实际是直接获得力量）、Feel No Pain “draw when you take damage”（实际是消耗时获得格挡）、Bag of Marbles “apply Vulnerable when you play Skills”（实际开战施加易伤）、Demon's Horn “reduces cost of Attacks”（实际是攻击牌击杀时回能）；这些都是没有工具时的错误先验。
- B8 B_FULL 重试：输入 3,090、输出 5,972（reasoning 5,459）、53.0s、`LENGTH`，回答在 “Strength 体系...” 处截断；它引用了 ic-014/ic-019，说明证据注入本身能产生结构化答案，但 512 可见输出上限不足以容纳长答案。

| # | 问题 | 结论 | 证据与说明 |
|---:|---|---|---|
| 1 | 是否正确理解用户问题？ | **正确（F）** | 都识别为“给我一个 Ironclad build 建议”；D 自动假设 STS1 并在 Prompt 说明下可接受；开放性问题没有明确“只要一个路线/需要条件化”的回答契约。 |
| 2 | 是否正确选择工具？ | **部分正确/过度（F）** | `search_strategy` + `search_cards` 的方向正确；但 25 次 `search_cards` + 3 次 `search_relics` 远超回答 rubric 所需；C 用 `filter_cards` 枚举三类牌再逐个 `get_card`，虽然思路系统化，但造成 24 次调用与上下文膨胀。 |
| 3 | 工具参数是否正确？ | **大部分正确，有 2 类错误（F）** | D 有 1 次缺 `locale` 的 `INVALID_ARGUMENT`；C 有 2 次 `get_card` 参数无效；其余合法。`search_strategy` 用英文问题检索中文语料，是否影响相关性属于 U（未做离线召回实验），但从重复结果可推测不理想。 |
| 4 | 工具是否成功返回？ | **成功（F）** | 无异常、无 `ARCHIVE_UNAVAILABLE`；错误均以 JSON 字符串返回并计为 `EXECUTED`。 |
| 5 | 返回数据是否覆盖回答所需信息？ | **基本覆盖，但深度有限（F/I）** | 卡牌数据覆盖 Demon Form/Body Slam/Feel No Pain/Limit Break/Barricade/Fiend Fire/Corruption/Whirlwind/Dark Embrace/Reckless Charge/Burning Pact 等核心牌；策略片段覆盖腐化/消耗/格挡转伤害等（ic-019 直接给出无惧疼痛+黑暗之拥+腐化联动与启动费用）。语料只有 50 条平均 69.5 字的短片段、无“完整 build 指南”，不能提供完整排序与反例，但对 D19 rubric 的三条标准（一条可行路线、联动解释、过渡/防御缺口）数据是足够的。 |
| 6 | 模型是否正确理解并使用结果？ | **无法评价最终答案（F）；中间行为显示无法收敛（F/I）** | C/D 没有最终答案，只有固定 ROUND_LIMIT 文案；因此无法判断它是否能正确综合。A 的回答证明无工具时会产生事实错误；B_FULL 重试证明给证据可以开始组织答案但被长度截断。 |
| 7 | 是否出现重复、无效或低价值调用？ | **是（F）** | 3 次 `search_strategy` 结果重叠（ic-014 两次、ic-019 两次、ic-008/ic-007/ic-044 重复）；R4 后继续查 Twin Strike/Clothesline/Dropkick 等与 rubric 最低要求无关的牌；R5–R6 的遗物查询只覆盖少数且未进入任何回答；C 的 3 次 `filter_cards` 返回大列表后又 20 次 `get_card`。无 tool+arguments 完全相同重复，但语义/实体重复明显。 |
| 8 | 是否已获得足够证据却继续检索？ | **是（I，置信度高）** | 到 R3 结束，D 已有 3+ 条策略片段 + 11 个核心牌检索结果（Demon Form/Body Slam/Feel No Pain/Limit Break/Barricade/Fiend Fire/Corruption/Whirlwind/Dark Embrace/Reckless Charge/Burning Pact），足以写出一条有条件的 Strength/Exhaust/Block 路线；R4–R6 增加的多为边缘牌与遗物。C 在 R3 已拿到策略 + 3 个完整卡池列表 + 约 9 个 `get_card` 详情，仍继续到 20 个。 |
| 9 | 最终回答是否受到证据支持？ | **没有最终回答（F）** | C/D 最终答案均为固定失败文案；A 无工具且事实错误；B_FULL 重试部分受支持但截断。不能将“调用多”当作“答案质量好”。 |
| 10 | 问题发生在哪一层？ | **Agent Loop 停止/综合（主）+ Prompt/回答契约 + 上下文与输出长度（主）+ 策略语料深度（次）** | 不是数据不存在；工具也执行成功。关键是模型把开放题当成“尽可能验证所有牌”的检索任务，Java 侧没有证据充分性停止或强制合成，且单轮可发 10 个调用、轮数按轮而非按调用计。 |

**本题结论**：D19 是“**有数据、有工具，但无法在预算内收敛并输出**”的典型。它直接反驳两种简化判断：不是“工具能力不足导致查不到”，也不是“只是 RepeatGuard 没拦住精确重复”；核心是**停止条件、预算粒度、Prompt 任务契约、上下文/输出长度**共同作用。

#### D29 — 多敌战的选牌与开场决策

**采用记录**：A ERROR（60s 超时；B8 120s 重试 82.9s 成功但 `LENGTH`，输出 8,363 / reasoning 7,850，未采用）；B_FULL ERROR（60s 超时，未重试成功）；B_FIRST2 ERROR（60s 超时，未重试）；C_MINIMAL `ROUND_LIMIT`（6 请求，22 执行 + 4 skipped，23512/5808，69.0s）；D_CURRENT `ROUND_LIMIT`（6 请求，17 执行 + 6 skipped，23676/5173，63.0s）。

**D_CURRENT 轨迹要点（F）**
- R1：`search_strategy`（含 “第二层精英爬行者术士 Reptomancer”）+ `search_monsters(Reptomancer, zh)`。返回策略 ic-008（燔祭/三哨卫）、ic-014（全身撞击）、ic-007（第一幕精英）；怪物 `REPTOMANCER` 英文数据 + zh `{"name":"拜蛇术士","move_names":[""]}`，matchedLocale=en。
- R2：`search_monsters(Dagger, zh)` 命中（HP 20-25，Wound 9，Explode 25）；`filter_cards(color=ironclad, target=AllEnemies, limit=30)` 返回 `total=0`（STS1 的 target 枚举是 `AllEnemy`，不是 STS2 的 `AllEnemies`）；第二次 `search_strategy` 返回 ic-020/ic-014/ic-029。
- R3：`search_cards(旋风斩, zh)` 命中 Whirlwind；`search_cards(碰撞, zh)` 命中 Watcher 的 `BOWLINGBASH`（跨职业，因为 `search_cards` 不能按 color 过滤）；`search_cards(恶魔之火, zh)` 返回 `[]`（正确中文名是“恶魔之焰”）；`search_cards(铁斩波, zh)` 命中 Iron Wave。
- R4：`search_cards(横扫, zh)` 返回 `[]`（Cleave 中文名是“顺劈斩”）；`全身撞击` 命中 Body Slam；`Fiend Fire(en)` 命中；`放血` 命中 Bloodletting。
- R5：`Cleave(en)` 命中；`Reinforced Body(en)` 命中 **Defect** 牌（跨职业）；`Impatience(en)` 命中 **Colorless** 牌；`Feed(en)` 命中。
- R6：请求 `get_card(FIEND_FIRE, zh)`、`get_card(CLEAVE, zh)`、`search_cards(Clash/Second Wind/Impervious/Burning Bridge, en)` 共 6 个调用，全部 `SKIPPED` 并返回 `ROUND_LIMIT`；R6 输出 2,186（reasoning 1,862），耗时 26.4s，`finishReason=TOOL_EXECUTION`。
- C_MINIMAL：R1 查 monster/strategy；R2 查 monster/strategy；R3 **8 次** `get_card` 用显示名 `"Whirlwind"`、`"Cleave"`、`"Body Slam"`、`"Flame Barrier"`、`"Feel No Pain"`、`"Impervious"`、`"Offering"`、`"Spot Weakness"` → 全部 `found=false`；R4 用 `search_cards(en)` 成功恢复；R5 再查 `IMPERVIOUS/OFFERING/SHOCKWAVE` 命中，`PIERCING_WAIL`、`IRON_WIND` 未命中；共 **10 次 `found=false`**（8 次名称当 ID + 2 次不存在 ID）。R6 仍有 4 个 skipped 调用。C R1 策略返回 ic-014/ic-001/ic-020，R2 返回 ic-020/ic-014/ic-029。
- B8 D29 A：无工具，仅 85 input tokens，耗时 82.9s，output 8,363（reasoning 7,850），`finishReason=LENGTH`；说明重推理/长输出本身就能在 60s 下超时，与工具无关。

**数据与 rubric 对照（F/I）**
- rubric 3 点：① 长线单体输出好不代表能迅速处理召唤物；② 给出群攻或快速点杀匕首方案，如献祭/旋风斩；③ 按手牌和意图权衡清场、格挡或直接斩杀本体，不硬性规定顺序。
- 工具实际返回足以支持条件化回答：Reptomancer 180–190 HP（A 阶 190–200）、Snake Strike 13×2（A16×2）、Big Bite 30（A34）、Spawn Dagger；Dagger 20–25 HP、Wound 9、Explode 25；Ironclad AoE 有 Whirlwind、Cleave、Fiend Fire（以及命中失败的 Immolate）；策略片段有“面对多敌人不要只依赖随机伤害”等。
- 不足：归档 `monsters` 的中文 `move_names` 为空；没有招式权重/冷却/召唤数量/行为模式字段；`Spawn Dagger` 的 `intent=UNKNOWN`；策略语料没有 Reptomancer/Dagger/旋风斩条目（关键词统计：`拜蛇`=0、`召唤`=0、`旋风斩`=0；`匕首` 仅 1 条且是无关的 ic-038 路线片段）。因此“针对性战术细节”覆盖薄弱，但不至于无法按 rubric 给出条件建议。

| # | 问题 | 结论 | 证据与说明 |
|---:|---|---|---|
| 1 | 是否正确理解用户问题？ | **正确（F）** | 识别为“Ironclad 对 Reptomancer 的构筑/开场调整”；D 的 R1 查询把 Reptomancer 写成“第二层精英”，但归档 `act=beyond`（第三幕），属小事实错误（F）；C 把“大头”改成“史莱姆首领”也有实体误写（F）。 |
| 2 | 是否正确选择工具？ | **方向正确，但有明显错用/绕路（F）** | 策略 + 怪物 + 群体牌 + 卡牌详情是正确思路；C 用 `get_card` 传显示名 8 次是明显工具误用；D 用 `filter_cards` 查群伤方向正确但参数错导致 0；随后用 `search_cards` 猜中文名，多个空/错职业结果。 |
| 3 | 工具参数是否正确？ | **多处错误（F）** | ① `filter_cards target="AllEnemies"` 在 STS1 无结果（应为 `AllEnemy`，Schema 只给自由字符串“原始枚举值”，未列出 STS1/STS2 枚举差异）；② C 的 `get_card externalId="Whirlwind"` 等 8 个显示名（应为 `WHIRLWIND`）；③ 中文名猜错（“恶魔之火” vs “恶魔之焰”；“横扫” vs “顺劈斩”）；④ 无 color 约束导致搜到 Watcher/Defect/Colorless 牌；⑤ R1 query 把 Reptomancer 写成第二层精英。 |
| 4 | 工具是否成功返回？ | **成功（F）** | 所有实际执行的工具都返回 `EXECUTED`，无异常、无 `ARCHIVE_UNAVAILABLE`；但 `EXECUTED` 包含 `found=false`、空数组与 `total=0`，可观测性上被误算为成功。 |
| 5 | 返回数据是否覆盖回答所需信息？ | **覆盖最低 rubric 需求，但缺针对性战术/中文招式（F/I）** | 有 Reptomancer/Dagger 血量与招式、有 Whirlwind/Cleave/Fiend Fire/Body Slam 等；缺 Immolate（模型没检索到正确中文名，且策略只提“燔祭”）、缺怪物行为/召唤细节、缺 Reptomancer 专属策略语料；中文 `move_names` 为空。 |
| 6 | 模型是否正确理解并使用结果？ | **无法评价最终回答（F）** | C/D 最终都是固定 `ROUND_LIMIT` 文案；无最终答案。D 在 R6 仍请求 6 个工具；C 在 R6 仍请求 4 个。B8 A 的 120s 答案被 `LENGTH` 截断且未采用，不能作为质量证据。 |
| 7 | 是否出现重复、无效或低价值调用？ | **是，密度高（F）** | C：22 次执行中 10 次 `found=false`（约 45%）；D：17 次执行中 3 次错误/空（filter 0、两次中文名空），另有 2 次跨职业错误候选；D 与 C 都重复拿相似策略片段（ic-014 反复出现）；D R6 的 6 个调用中 `get_card(FIEND_FIRE/CLEAVE)` 与已返回的 `search_cards` 信息重复（search_cards 已含 description/upgradeDescription）。 |
| 8 | 是否已获得足够证据却继续检索？ | **是（I，置信度高）** | D 在 R2 已获得 Reptomancer + Dagger 核心数据与 2 次策略结果，R3–R5 已有 Whirlwind/Body Slam/Fiend Fire 等；对 rubric 最低要求已能组织“不要只用单体/长线输出，优先 AoE 清匕首，视手牌决定本体 vs 清场”的条件建议；仍继续到 R6 且触发上限。C 在 10 次空 found 后恢复检索，但最终也未合成。 |
| 9 | 最终回答是否受到证据支持？ | **没有最终回答（F）** | 不能把“工具调用多”当成答案质量；无法评估 D/C 的综合能力，因为没有输出。 |
| 10 | 问题发生在哪一层？ | **多因：Loop 停止/综合（主）+ 模型调用超时/长度（A/B 主因）+ 工具 Schema/参数（C/D 显著）+ 数据/语料缺口（次）** | 单看 D_CURRENT 的多次调用会误判为“停止条件导致”；但 A/B_FULL/B_FIRST2 没有任何工具也 60s 超时（B8 A 82.9s/7850 reasoning），说明模型请求层是独立故障；C 的 10 次 `get_card` 失败是工具契约问题；D 的 filter 0 是 Schema 问题；无论哪种，最终 C/D 仍死于缺少合成。 |

**本题结论**：D29 是全报告最重要的“反简化”案例：**同一题上同时存在模型延迟/输出长度、Loop 无合成、工具 Schema/ID 语义、语料覆盖四类问题**。如果只改停止条件（例如放大轮数），会更快耗尽时间/token；如果只改 Prompt，C 不会自动知道 `externalId` 必须是 `WHIRLWIND` 或 STS1 target 是 `AllEnemy`；如果只加数据，A/B 的超时与 D 的 ROUND_LIMIT 仍存在。另需注意：**没有证据证明本次主要是 locale 错误**——怪物用 zh 查询英文名称成功，`get_card` 的 zh 只影响展示语言，真正限制匹配语言的是按名搜索时传入的 `locale`；C 的 `get_card` 失败是 ID/显示名语义而非 locale 本身。

#### D41 — Anchor 的触发时机与数值

**采用记录**：A ANSWER（1 请求，80/722，10.0s）；B_FULL ANSWER（1 请求，281/248，2.7s）；C_MINIMAL ANSWER（2 请求，1 工具，4717/472，5.8s）；D_CURRENT ANSWER（2 请求，1 工具，4965/633，8.4s）。

**轨迹与回答（F）**
- D R1：`search_relics({"gameCode":"STS1","locale":"zh","keyword":"Anchor"})` → 命中 `ANCHOR`（英文 `Start each combat with 10 Block.`，中文“每场战斗开始时获得 10 点格挡”，tier Common 等；`matchedLocale=en`）。
- D R2 直接回答：id、英文/中文描述、触发时机（每场战斗开始一次）、10 点格挡、非每回合、无 counter；附带解释“发生在第一张牌之前”等属合理展开，未与工具冲突；对 color=null 的“通用/共享遗物池”解释略超出字段直接含义，可删。
- A 无工具也答对核心（模型先验知道 Anchor）；B 仅凭注入数据也答对；C/D 都只调用 1 次工具并停止。A/B 未在本次实际调用工具，不能替代工具行为验收。

| # | 问题 | 结论 | 证据与说明 |
|---:|---|---|---|
| 1 | 是否正确理解用户问题？ | **正确（F）** | 明确要 STS1 遗物 Anchor 的原始数据与触发时机/数值。 |
| 2 | 是否正确选择工具？ | **正确（F）** | 使用 `search_relics` 而非 `search_cards`，一次命中。 |
| 3 | 工具参数是否正确？ | **正确（F）** | `gameCode=STS1`、`locale=zh`、`keyword=Anchor` 全部合法，命中 `ANCHOR`。 |
| 4 | 工具是否成功返回？ | **成功（F）** | `EXECUTED`，返回 source+zh，含 description/flavor/tier/counter。 |
| 5 | 返回数据是否覆盖回答所需信息？ | **完全覆盖（F）** | 触发时机与格挡值均在 description 中；无需其他实体。 |
| 6 | 模型是否正确理解并使用结果？ | **正确（F）** | 回答的数量、时机、频率与返回一致。 |
| 7 | 是否出现重复、无效或低价值调用？ | **无（F）** | 1 次调用后停止。 |
| 8 | 是否已经获得足够证据，却继续检索？ | **否（F）** | 首轮命中后第二轮直接回答。 |
| 9 | 最终回答是否受到证据支持？ | **是（F）** | 核心断言均有 source/zh 字段支持；少量“进入第一回合即生效”属语义展开（I），不构成事实冲突。 |
| 10 | 问题发生在哪一层？ | **无失败层；这是工具、数据、Prompt、停止行为对齐的成功样例（F）** | 实体唯一、数据字段存在、答案只需单记录摘要、没有多步综合或证据冲突。 |

#### D43 — 缺少选项时的澄清

**采用记录**：A ANSWER（1 请求，71/254，3.3s）；B_FULL ANSWER（1 请求，110/333，4.6s）；C_MINIMAL ANSWER（1 请求，0 工具，2257/450，5.0s）；D_CURRENT ANSWER（1 请求，0 工具，2381/253，4.2s）。

**轨迹与回答（F）**
- D：1 次模型请求，`STOP`，0 工具调用；回答“你还没说是哪三张”，要求补充版本/职业/卡名或 ID/第二幕 BOSS 或精英与遗物/卡组。
- A 泛泛询问“什么游戏/三张图”，扩展到塔罗等领域；B 指出数据为空并追问；C 要求版本、职业、三张牌、局面并说明会核对实际数据，但追加了缺依据的第二幕敌人示例；D 最简洁，满足 rubric 的“明确缺三张、追问、给可执行补充格式”的最低要求。

| # | 问题 | 结论 | 证据与说明 |
|---:|---|---|---|
| 1 | 是否正确理解用户问题？ | **正确（F）** | 指出缺少三张候选与局面，不编造卡名，不假装看见图片。 |
| 2 | 是否正确选择工具？ | **正确（F）** | 信息不足，无需工具；直接追问。 |
| 3 | 工具参数是否正确？ | **不适用（F）** | 0 工具调用。 |
| 4 | 工具是否成功返回？ | **不适用（F）** | 无工具。 |
| 5 | 返回数据是否覆盖回答所需信息？ | **不适用（F）** | 无数据可查，问题本身缺输入；B_FULL 的空证据不能当作真实检索失败。 |
| 6 | 模型是否正确理解并使用结果？ | **正确处理信息不足（F）** | 没有臆造候选，追问版本/职业/牌名/BOSS 等决定性信息。 |
| 7 | 是否出现重复、无效或低价值调用？ | **无（F）** | 0 调用。 |
| 8 | 是否已经获得足够证据，却继续检索？ | **不适用；正确停止（F）** | 首轮即停止。 |
| 9 | 最终回答是否受到证据支持？ | **是（F）** | 只陈述“缺少候选”这一事实，未做无依据推荐。 |
| 10 | 问题发生在哪一层？ | **成功样例（F）** | 识别信息不足；Prompt 中“信息不足时追问”的行为在无工具情形下有效；V2 应把澄清单独计分，避免强制每题检索。 |

### 2.3 EXP-001 总体发现（不把单题现象泛化）

1. **真正的停止失败集中于多跳/开放题**：5 条 `ROUND_LIMIT` 全在 D01 C、D19 C/D、D29 C/D；D41/D43 都在 1–2 轮内停止。说明简单实体查询/信息不足题不是主要风险，**开放题与多跳题的收敛机制缺失**才是。
2. **模型请求层故障与工具循环无关**：D04 A（无系统 Prompt/工具）、D19 B_FULL（只有注入证据）、D29 A/B_FULL/B_FIRST2（只有问题或证据）都在 60s 超时；B8 用 120s 重试后 D29 A 仍需 82.9s/7,850 reasoning tokens。这与“Agent 轮数太多”是两条独立原因，不能混为“所有问题都是停止条件造成的”。
3. **工具层错误是真实但次级的放大器**：D29 C 10/22 次 `found=false`、D19 D 1 次 `INVALID_ARGUMENT`、D19 C 2 次无效 `get_card`；没有导致 Loop 异常，但浪费轮次/上下文，并制造“已尝试很多”的假象。
4. **证据边界失败不依赖调用次数**：D04 D/C 只调 2–4 个工具就停止，却把无数据支持的商店 UI 讲成确定结论；B_FULL 反而更忠实。D01 D 有正确主题但自相矛盾并补数。
5. **模型在无工具时并不“空白”**：D41 A 直接答对 Anchor；D19 A 却出现多条机制错误；D01 A 完全脱离游戏语境。说明模型先验既可能帮忙也可能污染答案，**工具的价值是把事实外置并可核验，而不是保证模型必然遵守工具结果**。
6. **归档预算/重试条件影响实验有效性**：B8 的 `outputTokens` 累计 14,335 超过 6,000 导致 D29 B_FULL 被拒、B_FIRST2 未执行；这提醒 V2 评测要固定预算模型与完整记录，不能把缺失结果当模型失败，也不能在不同预算下比较 C/D。

---

## 3. 工具体系审计

### 3.1 工具能力清单

| 工具 | 解决什么问题 | 关键参数 Schema | 数据源/实现 | 返回结构 | 已知问题与 Trace 证据 |
|---|---|---|---|---|---|
| `search_cards` | 按牌名/片段查卡牌候选，最多 10 条，首选语言空则回退另一语言 | `gameCode` enum(STS1/STS2)、`locale` enum(zh/en)、`keyword` string；必填全部 | PostgreSQL `cards` JOIN `card_translations`，`ILIKE` 名称包含，精确名优先 | JSON 数组 `CardInfo`（externalId/name/cardType/rarity/color/cost/damage/block/description/upgradeDescription + matchedLocale/exactName） | 只能按名称，不能按效果/职业/类型；无 color 过滤导致 D29 D 搜“碰撞”返回 Watcher 的 BOWLINGBASH，搜 “Reinforced Body” 返回 Defect；无别名/拼音；空结果无提示；`matchedLocale` 在回退后表示命中语言，但调用方仍需自行判断 |
| `get_card` | 已有 `externalId` 时查完整详情（目标、关键词、升级 JSON、变体、模板） | `gameCode` enum、`externalId` string（强调保留原始大小写）、`locale` enum；必填全部 | PostgreSQL `cards` + 左连 `card_translations`（请求语言优先，回退 en） | `{"found":true,"card":{...CardDetail...}}` 或 `{"found":false,"message":"未找到指定卡牌"}` | D29 C **8 次**显示名当 ID 全失败（加上 2 次不存在 ID 共 10 次 found=false）；`found=false` 不含候选或“请先用 search_cards”提示；返回包含 imageUrl、descriptionTemplate、vars、variants、translationFallback 等大部分问题不需要的底层字段；严重依赖模型记住 ID 语义 |
| `filter_cards` | 按职业、类型、稀有度、目标、费用、星费、分页筛选/计数 | 必填 `gameCode`/`locale`；可选 `color`/`cardType`/`rarity` enum、`target` 自由 string、`costMin/Max/costCode(-1/-2)/starCost/limit/offset` | PostgreSQL 动态 WHERE，`CardPage`（total/limit/offset/hasMore/items 简表） | 紧凑分页 `CardPage`，items 无描述 | `target` 未给枚举值且两代不同（STS1 `AllEnemy` vs STS2 `AllEnemies`），D29 D 传 `AllEnemies` 得 total=0；`costCode` 暴露原始数据库编码；不支持按效果/机制筛选，D29 无法直接找“Ironclad 群伤牌”；`limit` 50 让模型一次读几十条列表（D19 C 3 次 filter 返回 ~11.6k 字符） |
| `search_strategy` | 仅 STS1 IRONCLAD 的策略建议向量检索 top-3 | `question` string(≤1500)、`gameCode` string、`character` string；非 enum，必填全部 | `corpus.jsonl`（50 条 zh 短片段，来自 3 个来源/6 个 URL）+ 预计算 1024 维向量缓存 + `text-embedding-v4` 查询向量；余弦相似度 top-3 | JSON 数组 `{id,text,source}`；无 score | 用自然语言问题直接 embed，无 topic/实体/版本预过滤、无相关性阈值；D19 三次查询结果大量重叠；D29 返回的 ic-008/ic-014/ic-020 非 Reptomancer 专属；只有 STS1/IRONCLAD，无 locale 参数；错误只有 `ONLY_STS1_IRONCLAD`/`INVALID_ARGUMENT`/`STRATEGY_UNAVAILABLE` 码，无 message/恢复提示；`@ConditionalOnProperty` 未配置时工具直接消失，评测/部署易混淆 |
| `search_relics` | 按名称/别名/ID 查遗物，最多 5 条 | `gameCode` enum、`locale` enum、`keyword` string；必填 | `data/{sts1,sts2}/relics.json` + `localization/zh.json` 的 `relics`，文件首次使用加载并缓存 | JSON 数组 `{source:原英文对象, zh:中文对象或null, matchedLocale, exactName}` | 返回完整 `source`（含 flavor/image_url 等）较重；D04 只找到遗物描述，无法覆盖商店实现；D41 成功；Nunchaku 描述缺次数（中英文都缺）；`ARCHIVE_UNAVAILABLE` 会吞掉缺文件/解析异常，不区分配置错误和数据缺失 |
| `search_potions` | 按名称/别名/ID 查药水 | 同上 | `potions.json` + zh | 同上 | D04 C 查 `Potion` 返回 5 个不相关药水；无“是否可获得/商店购买”影响字段；工具描述没有说明不包含商店交易规则 |
| `search_monsters` | 按名称/别名/ID 查怪物血量/招式 | 同上 | `monsters.json` + zh | 同上（source 含 hp/moves/act/intent） | D29 命中但中文 `move_names` 为空（`[""]`）；无招式权重/冷却/召唤/阶段转移字段；`Spawn Dagger` intent=UNKNOWN；中英信息不对称，返回结构嵌套深 |
| `search_events` | 按名称/别名/ID 查事件及选项 | 同上 | `events.json` + zh | 同上（含 options/description/outcome） | 描述/outcome 多为空（数据缺口，非工具问题）；无前置条件/分支结构；D27 基线曾被用于事件查询成功，但选项“Lose X HP”中的 X 无法从数据解释 |
| `search_keywords` | 按名称/别名/ID 查关键词定义 | 同上 | `keywords.json` + zh | 同上 | 只读 `keywords.json`，不读 `mechanics.json`；`Energy`/`Max Energy` 均无条目（D01 R1 空）；48 条关键词缺少能量上限、商店购买等规则；来源字段等冗余 |

**其他非工具但影响工具使用的事实（F）**
- `ToolRegistry` 只按 name 分发并处理 `UNKNOWN_TOOL`，不做统一 Schema 校验、参数归一化、结果规范化或异常兜底（`ToolRegistry.java:47-63`）。
- 每个工具自行解析 JSON/校验/报错：错误格式不统一（`error` + `message` / 仅 `error` 码 / `found=false` / `[]`），且都作为普通字符串返回；Loop 无法从“字符串”层面区分“成功空结果”“参数错”“数据不可用”“系统异常”（只在抛出 RuntimeException 时中断）。
- `CardDetailTool` 捕获 RuntimeException 后记录日志并重新抛出（`CardDetailTool.java:68-75`）；`StrategyTool` 对 `UnsupportedOperationException` 重新抛出，其余 RuntimeException 吞成 `STRATEGY_UNAVAILABLE`（`StrategyTool.java:78-85`）；`ArchiveTools` 吞掉 Jackson/IllegalState 成 `ARCHIVE_UNAVAILABLE`（`ArchiveTools.java:105-107`）。恢复语义不一致。

### 3.2 重点回答七个问题

1. **每个工具具体解决什么问题？** 见上表。总体分工合理：名称候选（search_cards）、详情（get_card）、结构筛选（filter_cards）、策略经验（search_strategy）、五个档案实体查询（Archive）。
2. **是否存在职责重叠？**
   - **有重叠（F）**：`search_cards` 已返回 `description`、`upgradeDescription`、费用、伤害、格挡、类型、颜色（`CardInfo`），对 D19/D29 大多数回答已足够；`get_card` 额外提供的 `target/vars/upgrade/variants/template/packs` 并非每题必需。D29 D 在 R3/R4 已通过 `search_cards` 看到 Fiend Fire/Cleave 的描述，R6 仍试图 `get_card(FIEND_FIRE/zh)`、`get_card(CLEAVE/zh)`（被 skipped），说明模型把两者当成“候选/详情”两阶段流程，但实际信息重叠导致冗余。
   - **五个 Archive 工具结构完全重复**：都是 `Lookup(category,label)` 的同一实现（`ArchiveTools.java:27-105`）；单独注册有利于模型路由，但内部可共享统一返回规范/查询层，不必合并为一个工具。
   - **filter_cards 与 search_cards 互补但不重叠**：前者无名称/效果，后者只有名称；问题是模型会把 `target=AllEnemies` 当作“群伤”语义筛选，工具说明只说“作用目标原始枚举值”，未说明为何返回 0。
3. **是否存在模型难以正确理解的参数？**
   - **有（F）**：`externalId`（大小写敏感原始 ID，不是显示名称，D29 C 8 次错用）；`target`（两代枚举不同，Schema 未列出，D29 D 传 `AllEnemies` 得 0）；`costCode`（-1/-2 原始编码，未说明含义 X/不可打出，虽工具描述有“特殊费用原始编码”但需要游戏知识）；`locale`（`search_cards` 描述说明是“输入牌名的语言，与回答语言无关”，而其他工具是“优先匹配语言”，语义不完全一致）；`search_strategy` 的 `character`（要求 `"IRONCLAD"` 大写英文 ID，但非 enum 且无大小写归一，错误时返回 `ONLY_STS1_IRONCLAD` 而不是参数错误）；`limit/offset` 分页（模型很少需要，D19 C 用 50 一次返回大量列表）。
4. **是否存在不必要地暴露底层数据库实现细节？**
   - **有（F）**：`filter_cards` 暴露 `costCode`、原始 `target` 枚举、`starCost`（STS1 全为 0 仍暴露）、`limit/offset`；`get_card` 返回 `imageUrl`、`descriptionTemplate`、`vars`/`upgrade` 原始 JSON、`translationFallback/resolvedLocale`、`variants`；Archive 返回 `source` 原对象（含 `image_url`、`icon`、`flavor`、内部字段）与 `zh` 包装。它们增加上下文 tokens，也让模型需自行判断哪些是“可回答事实”。
   - 反过来，有些**应该暴露的规则数据没暴露**：`mechanics.json`（升降阶、地图房间、核心概念、球/姿态）完全没有任何工具读取；`character_mechanics` 为空；`keywords.json` 只有 48 条且无 ENERGY。
5. **是否缺少某类实际需要的工具？**
   - **对六道题的直接缺口**：
     - **缺少按卡牌效果/机制检索**：D01 想找“产能牌”、D29 想找“Ironclad 群伤牌”，`filter_cards` 明确“不支持按效果或流派筛选”，只能靠模型猜牌名；这是 D01/D29 大量空搜的直接原因之一。
     - **缺少机制/规则查询**：`mechanics.json` 已有 ascension/map_rooms/core_concepts/orbs/stances 等数据，但未接入；D01 的能量规则、D24 的进阶规则等无法检索。
     - **缺少商店/购买行为数据来源**（不是工具问题，而是数据不存在）：D04 的购买拦截/扣金/UI 提示无法从现有归档得到。
     - **策略工具只支持 STS1 IRONCLAD**，对 STS2（D18/D28/D34 等）与 Watcher/Silent/Defect（D20 等 dev-v1 题）无策略知识。
   - **建议**：不要盲目新增更多实体工具；优先补“机制/效果查询”这一类真实空缺，并复用现有 `filter_cards`/`search_keywords` 的入口，避免工具目录膨胀导致路由更不稳定。
6. **是否应该重构现有工具，而不是增加工具？**
   - **应该先重构（I/F）**：`get_card` 的 `NOT_FOUND` 应带“可能原因：传入的是显示名而非 externalId；请先用 search_cards 确认”；`filter_cards.target` 应提供按代枚举或统一语义值（`ALL_ENEMIES` 映射 STS1 `AllEnemy`/STS2 `AllEnemies`）；`search_cards` 增加可选 `color` 过滤与名称别名/归一化；Archive 返回紧凑结构并明确 `translationMissing`；统一错误 envelope；`StrategyTool` 增加 topic/entity 元数据过滤、score/阈值、空结果；统一 `gameCode/locale` 为 enum、`character` 为 enum；`search_strategy` 可补 `locale` 或固定文档语言说明。
   - 在重构后仍缺的“效果/机制检索”再作为一个小工具或 `filter_cards` 扩展加入，而不是先堆工具。
7. **工具返回结果是否适合直接交给 LLM 使用？**
   - **部分不适合（F/I）**：Card 工具返回较结构化但仍包含原始字段；Archive 返回 `source`+`zh` 嵌套且长（D29 Reptomancer 一次 618 字符，D19 多个 get_card 500–776 字符）；`search_strategy` 返回 3 条短文本较合适但无 score/相关度；错误返回形态不统一，且无 `hint`/`retryable`/`status` 字段；空结果与失败无法在协议层区分。对上下文预算与模型判断都造成负担。

### 3.3 D29 专项：locale / externalId / 空结果恢复 / 重复检索

| 现象 | F 证据 | 根因层级 | 结论 |
|---|---|---|---|
| **locale 不匹配** | D29 D 用 `locale=zh` 搜 `search_monsters(keyword=Reptomancer)` → `matchedLocale=en`，`zh.move_names=[""]`；用 zh 猜牌名“恶魔之火”“横扫”返回 `[]`，改用英文 `Fiend Fire`/`Cleave` 才命中；D29 C 用英文显示名调 `get_card(locale=zh)` 全部 found=false | 数据翻译缺口 + 工具返回未明确提示“输入语言与返回语言/命中语言不同” + 模型中文词汇不足 + 按名搜索时 locale 限制匹配语言 | 不是简单“模型 locale 参数写错”：参数合法，结果是多语言实体名不齐、工具只返回 `matchedLocale` 而不给别名/建议。应优先修数据（monster move_names）和工具提示（空结果/不确定名称时建议英文或 search_cards），而不是只改 Prompt。旧 B 证据中 Exploder 以 zh/en 查药水都空，换语言不能纠正类别。 |
| **externalId 与显示名称混淆** | D29 C 连续 8 次 `get_card(externalId="Whirlwind"/"Cleave"/"Body Slam"/"Flame Barrier"/"Feel No Pain"/"Impervious"/"Offering"/"Spot Weakness")` 均 `found=false`；随后 `search_cards(kind="en")` 全部命中 | 工具契约 + Prompt（C_MINIMAL 去掉了“只有牌名先 search_cards”的显式规则）+ 模型没有从 Schema 理解“原始 ID” | D29 D_CURRENT 的完整 Prompt 避免了此错误，但 C_MINIMAL 没有；说明**提示与工具描述共同承担了关键 contract**，不能依赖模型自己猜。工具应返回 `found=false` + `hint: "display name? use search_cards first"`，且可考虑 `get_card` 对 `externalId` 做明确格式校验/提示；不建议直接放宽为模糊名称匹配（会引入歧义）。 |
| **空结果后的错误恢复** | D29 D：`filter_cards(target=AllEnemies)` 返回 `total=0` 后立即改用 `search_cards` 猜中文名；没有重试正确 `AllEnemy`；`search_cards("碰撞")` 返回 Watcher 卡未察觉职业不符；D29 C：10 次 `found=false` 后才切换 `search_cards`；D01：`search_keywords(Energy)` 空后扩散到多类别/多代 | Schema/工具返回契约 + 模型策略 + 无显式错误恢复策略 | 空结果不被区分（`[]`、`total=0`、`found=false` 都只是普通返回）；工具没有 `candidates`/`hint`/`status`；模型靠猜恢复。应在工具层给出原因与最接近候选/建议，在编排层对连续空结果计数并限制扩散。 |
| **重复检索** | D19 D：25 次 `search_cards`、3 次 `search_strategy`（ic-014/ic-019 重复）；R6 2 个 `search_relics` skipped；D29 D：重复 `search_strategy` 返回重叠片段，R6 `get_card` 与已有 `search_cards` 信息重复；D01 D：同主题跨工具/跨代 12 次调用中 6 次空 | 编排/上下文层 + 工具语义重叠（search_cards/get_card）+ 模型规划 | 没有精确 tool+args 重复（F），所以 **RepeatGuard 即使修 bug 也拦不住这些**；需要“实体/查询级证据账本 + 增量判断 + 预算 + 停止策略”，不能只靠扩充 RepeatGuard 的精确匹配。相同策略结果出现在不同查询/不同运行中，不能算同一会话重复执行。 |

---

## 4. 数据与知识库审计

### 4.1 实际覆盖情况（F）

| 数据类别 | STS1 | STS2 | 来源/备注 |
|---|---:|---:|---|
| 卡牌（DB/归档） | 360 | 577 | DB 合计 937；归档同数；`docs/RETRIEVAL_CAPABILITY_AUDIT.md` 已审计类型/颜色/费用/目标 100% 非空 |
| 卡牌翻译行 | 约 360 en + 359 zh | 约 577 en + 577 zh | 合计 1,873 行（DB header）；STS1 zh 升级描述仅 91/359 有文本，STS2 zh 仅 2/577；STS1 IMPULSE 缺中文整行；STS2 13 张卡英文描述空串/中文 NULL（审计文档） |
| 遗物 | 181 | 296 | 归档 JSON + zh 均各有条目；zh 匹配 181/181、296/296（工具按 ID 查） |
| 药水 | 42 | 63 | 同上 |
| 怪物 | 68（66 有招式） | 111（89 有非空招式） | STS1 zh 匹配 66/68；部分译文 `move_names` 为空（如 REPTOMANCER/DAGGER）；无招式不能直接判为错误 |
| 事件 | 52 | 66 | STS1 52 个事件有 zh；选项描述/outcome 大面积空（归档结构限制） |
| 关键词 | 48 | 7 | 只覆盖部分游戏术语；STS1 无 ENERGY 条目；STS2 关键词极少 |
| powers / 角色 | 146（zh 142）/ 4 | 241 / 5 | 无独立工具入口 |
| mechanics.json | 7 个分区（ascension 20 级、map_rooms 6、core_concepts 9、orbs 4、stances 3、character_mechanics 空、keywords 48） | 7 个分区（同为 7 键） | **当前没有任何 Agent 工具读取该文件**；且 ENERGY 核心概念只有 `"Not enough Energy."`（STS2 只有出牌用途），无能量上限规则；仅打通文件也不解决 D01 上限问题 |
| 策略语料 | 50 条，仅 STS1/IRONCLAD，zh，3 个来源/6 个 URL（2 攻略 + 4 条论坛回复）；topic 均匀 10×5；平均 69.5 字，最长 86 字 | 无 | 文件 `knowledge-lab-dec18/v1/corpus.jsonl`，SHA-256 44df25b2... 与 EXP-001 policyVersion 一致；evidence 为 editorial_paraphrase，非实测/未验证胜率；`target/vector-cache` 有 50 份对应向量（共 65 个缓存文件，含历史遗留） |
| 战斗日志/统计 | 有本地记录但与本题无关（归档另有 127 局/2254 次选牌等历史记录）；未接入 Agent | 有本地记录 | 没有胜率/选取率统计工具或数据接入 |

**数据断层（F）**
- 数据存在但不可检索：`mechanics.json` 存在（ascension/map_rooms/core_concepts 等），但 `ArchiveTools` 只有 `relics/potions/monsters/events/keywords` 五个 `Lookup`，`keywords` 只读 `keywords.json`；`search_knowledge` 无法拿 mechanics。`keywords.json` 无 ENERGY，而 `mechanics.json` 的 ENERGY 条目是占位符。
- 数据存在但语言不完整：monsters 的 zh `move_names` 为空；STS1/STS2 zh 升级描述覆盖率低；`get_card` 虽会标注 `translationFallback`，但模型未必利用。
- 数据部分存在但深度不足：策略语料 50 条短片段无“完整构建指南/对局条件/胜率”；REPTOMANCER/匕首/旋风斩等检索词命中为 0（`匕首`仅命中无关的“仪式匕首” ic-038）；D19/D29 只能得到通用片段（ic-014/ic-008/ic-019/ic-020 反复出现），无法支撑高置信度的“构筑优先级/开局逐回合策略”。同时库内 011–013 有直接力量联动，但 D19 的英文力量查询未命中前三，说明有排序/查询改写问题，不只是库内缺失。
- 数据不存在：D04 的商店购买实现（是否显示药水栏、是否扣金、提示行为）在归档/DB/语料中都没有；D01 的“能量是否有 max 上限/COFFEE DRIPPER 如何改变每回合基础值/Nunchaku 次数”没有完整条目；D29 的敌人招式权重/冷却/召唤规则/阶段行为不存在。

### 4.2 为什么 D41 类事实查询能成功，而 D19 类构筑建议困难？

| 维度 | D41（Anchor 遗物事实） | D19（Ironclad build 建议） |
|---|---|---|
| 实体与问题类型 | 单一、命名明确、唯一实体 | 开放类别，无唯一答案，牵涉十余张牌 + 遗物 + 过渡 |
| 数据粒度 | 一条遗物记录即包含全部答案字段（时机 + 数值） | 卡牌库有单卡描述，但“哪些卡组合成好 build”需要跨实体推理；策略语料只有零散短片段，没有完整构筑指南 |
| 检索路径 | `search_relics(Anchor)` 一次命中 | 需先策略检索、再实体发现、再详情核对；名称/效果/职业枚举都可能错 |
| 回答形状 | 1–2 句摘要即可满足 rubric | 需要路线选择、联动解释、过渡/防御缺口；输出长，容易触发 512 可见 token 上限 |
| 工具与停止 | 首轮命中，模型自然停止（2 请求） | 模型倾向“把所有可能的核心牌都验证一遍”，R4 起已足够却继续到 R6；没有停止判断 |
| 失败后果 | 工具/数据存在即成功；无工具 A 也能靠先验答对 | 策略语料覆盖不足 + 模型过度检索 + 长 reasoning/输出 → 轮数/长度/超时 |

**四类区别（直接回答任务要求）**
1. **数据确实不存在**：D04 商店购买行为/扣金/UI；D01 能量上限规则；D29 敌人行为权重/中文招式名；策略语料无 Reptomancer 专属条目。→ 需要补数据/补规则，不是改 Prompt 能根治。
2. **数据存在但无法检索**：`mechanics.json` 未被工具暴露；`search_cards` 不支持按效果/职业过滤；`filter_cards.target` 跨代枚举无提示；中文招式缺失；D19 力量联动片段未被查询命中。→ 改工具/Schema/数据投影与检索。
3. **数据检索成功但模型没有使用/错误使用**：D01 D 已有 Coffee Dripper 却写“无遗物永久增加”、有 Nunchaku 却补“每 3 次”；D19 C/D 已有很多卡牌详情却未综合；D29 D 已有 Reptomancer/Dagger/AoE 证据却在 R6 继续要工具；D04 B 已正确使用边界。→ Prompt/停止/合成/证据校验。
4. **数据本身不足以支撑复杂推理**：策略语料仅 50 条平均 69.5 字的编辑摘要、无 build 级分层、无对局条件/反例/胜率；单卡描述无法推导完整的“过渡/防御缺口/路线选择”。→ 需要更有结构的策略知识（条件-动作-反例-来源），但不能靠盲目扩大向量库，必要时先做离线召回评估再扩。

**判断**：D41 的成功不代表“静态数据足够支撑策略”；D19 的失败也不代表“静态数据完全不能支撑策略”。实际是：**事实查询的“实体→记录→摘要”链路与现有数据/工具体系匹配；策略任务需要“问题解析→策略证据→实体核验→条件化综合”，而其中策略证据深度、工具效果检索、停止/综合机制都不足。**

---

## 5. Agent Loop 审计

### 5.1 逐项回答

1. **当前 Agent 如何决定调用工具？**
   - **F**：完全由 LLM 决定。每轮把完整 `messages` + 9 个 `ToolSpecification` 发给模型；模型返回 `toolExecutionRequests()` 即执行，没有 Java 侧路由/意图分类/参数补全/相关性检查（`AgentService.java:78-123`）。Prompt 只给一般性路由建议（如“只有牌名时先 search_cards”“同名消歧”）。
2. **谁负责控制 Agent Loop？**
   - **F**：`AgentService.run` 的单个 `while (true)` 控制循环（`AgentService.java:77-130`）；Java 控制工具执行、轮数上限、RepeatGuard 与 Trace；LLM 控制继续/停止与调用内容。
3. **如何判断任务已经完成？**
   - **F**：只判断 `aiMessage.hasToolExecutionRequests()` 为 false → `ANSWER`；没有证据充分性判断，没有任务类型完成条件，没有对答案非空/是否满足必填项/是否引用证据/`finishReason` 是否 `LENGTH` 的检查（`AgentService.java:91-94`；`AgentTrace.finish` 直接接受文本）。
4. **是否存在有效的证据充分性判断？**
   - **F：不存在。** `toolRounds` 只统计执行轮数；`RepeatGuard` 只检测单调用、`get_card`/`search_cards`、连续相同参数的重复（`RepeatGuard.java:22-59`）；没有“新增实体数/新增有效证据/连续空结果/结果集覆盖”等指标；也没有让模型先声明已知/未知的协议。D19/D29 的证据获取已足够但 Loop 仍继续，直至 5 轮后用固定文案失败。
5. **达到最大工具轮数后如何处理？**
   - **F**：第 6 次模型请求先发出（已付费/耗时），若响应仍有 Tool Call，则这些调用保持 `SKIPPED` 不执行，直接返回 `ROUND_LIMIT` 固定文案；不会发起“只总结已有证据”的额外请求（`AgentService.java:91-97`；`AgentTrace` 预测到 `SKIPPED`）。D01 C、D19 C/D、D29 C/D 均如此；D01 C R6 2 个 skipped、D19 C R6 8 个、D19 D R6 2 个、D29 C R6 4 个、D29 D R6 6 个。
6. **工具调用失败后如何恢复？**
   - **F/I**：没有通用策略。参数错误/空结果由模型自行决定下一步；异常要么被工具吞成错误 JSON（Archive/Strategy 部分异常），要么抛出 RuntimeException 终止整次调用（CardDetailTool 重新抛，AgentService catch 记录 error 后抛出）。没有 `retryable` 分类、有限重试、错误 envelope 或局部失败隔离；一次 batch 内一个工具抛异常会使整轮/整次请求失败。Trace 中 D19/D29 的 `INVALID_ARGUMENT`、`found=false`、`total=0`、`[]` 都被记为 `EXECUTED`，Loop 无感知。
7. **是否存在重复检索和上下文膨胀？**
   - **F：存在。** 每次请求发送完整 history；工具结果原样追加（D19 D 输入 tokens 从 2380 → 2758 → 4106 → 5251 → 6705 → 7667；序列化输入字节 8599 → 31152；D29 C 从 2271 → 5770 tokens / 8107 → 23084 bytes）；工具结果没有压缩/去重；RepeatGuard 对 batch 每次都 `reset()`（`RepeatGuard.java:24-27`），而 D01/D19/D29 所有轮次都是多调用或非目标工具，因此**一次都没有拦截**（最终没有 REUSED 或 REPEAT_LIMIT）。D19 D 31 次工具调用、D29 C 22 次、D01 D 12 次中大量语义重复/低价值。
8. **当前架构是否过度依赖模型自行规划？**
   - **F/I：是。** 计划、工具选择、一次发多少调用、参数构造、出错恢复、何时停止、如何回答全部由 LLM 决定；Java 仅提供静态 Tool 目录与硬上限/精确重复保护。Trace 显示模型在 D19/D29/D01 中采用“广撒网”策略（每轮 2–10 个工具），没有计划阶段/证据状态/预算反馈。正因如此，比较弱的模型或稍长的问题就会放大为不可控成本/轮数/超时。

### 5.2 关键缺陷清单（源码 + Trace）

| 缺陷 | 源码/证据 | 影响 |
|---|---|---|
| 上限检查在请求之后 | `AgentService.java:86-97`；D19 D R6 2 个 skipped、D29 D R6 6 个 skipped | 第 6 次请求已产生成本；到上限后无合成机会，直接失败 |
| `MAX_TOOL_ROUNDS` 只按轮，不按调用数 | 一次响应可带 10 个 Tool Call（D19 D R4）；D29 D R2 2 个等 | 轮数 5 可对应 31+ 调用；单轮上下文暴涨 |
| RepeatGuard 覆盖极窄 | 仅单调用轮且 tool ∈ {get_card, search_cards}，精确 JSON 参数（`RepeatGuard.java:24-59`） | D01/D19/D29 全部多调用轮被 `reset()`；不覆盖策略/档案/filter；无法识别跨工具、跨语言、跨代等价查询；D19 大量不同实体精确缓存也无解 |
| 无预算/超时/成本反馈 | 只有轮数；Trace 记录了 token/耗时但 Loop 不使用 | D29/D19 持续到 6 轮；TimeoutException 直接 ERROR 无降级 |
| 到达上限无 final synthesis | `AgentService.java:96-97` | 5 条 ROUND_LIMIT 中 4 条其实已有足够证据（D01/D19/D29）；用户得到零信息固定文案 |
| 工具错误与成功不可区分 | JSON 字符串直接 append；Trace 状态只有 EXECUTED/FAILED/REUSED/SKIPPED（`AgentTrace.java:32-50`） | 124 次执行中大量空结果/参数错未进入编排可见指标；`toolErrors=0` 是假象 |
| 未处理截断/空响应 | `ANSWER` 分支直接返回 `aiMessage.text()`；无 finishReason/非空/完整性检查 | D19 A 是 `LENGTH` 截断答案仍被记为 ANSWER；D19 C/D 的 LENGTH 轮伴随残缺工具参数 |
| 上下文只增不减 | `AgentService.java:115-128`；D19 D input 2380→7667、D29 C 2271→5770 | 输入 tokens/耗时随轮增长；无关结果挤占上下文 |
| 无会话/历史 | 每次 `run` 新建 `messages`；D45 `UNSUPPORTED_HISTORY` | 多轮题（D31-D40/D45 等）当前无法在生产路径处理；不属于本次 EXP-001 6 题主因 |
| 生产/实验请求配置不一致 | `LangChainClient` maxRetries=2、无显式 timeout/maxTokens/reasoning；EXP-001 maxRetries=0/maxOutputTokens=512/60s | 线上超时/重试行为与实验不同；V2 需统一可观测配置 |

---

## 6. 模型能力是否构成瓶颈

### 6.1 判断原则

EXP-001 **没有严格多模型横向比较**：只有 `qwen3.8-flash` 一个模型、每题每变体 1 次、温度 0.2、各变体/重试条件不完全一致。因此不能得出“Qwen 能力不足，需要换模型”的结论。可以确认的是某些**可观察行为**：长 reasoning/长输出导致超时/截断、工具参数偶发无效、在长上下文中反复请求工具、证据使用出现自相矛盾与过度外推/补数。这些行为可能由模型能力造成，也可能由 Prompt、工具契约、上下文规模、请求参数（reasoning 未受限、max tokens 错误理解）或评测样本导致。

### 6.2 错误归因建议

| 错误/现象 | 可能通过改进工具设计解决 | 可能通过改进 Prompt 解决 | 需要 Agent 编排解决 | 可能确实需要更强模型/参数控制 |
|---|---|---|---|---|
| D29 C `get_card` 显示名当 ID（8 次名称当 ID，共 10 次 found=false） | 是（错误提示、字段说明、可选 `search_cards` 建议；甚至接受名称+消歧返回） | 是（C_MINIMAL 缺规则；D 未犯） | 可加工具调用前参数规范化/合法性预检 | 若提示后仍反复犯，需更强模型 |
| D29 D `filter_cards target=AllEnemies` 得 0 | 是（按代枚举/语义映射/返回合法值提示） | 部分（Prompt 提醒代际差异） | 可记录空结果并限制扩散 | 不一定 |
| D29 中文猜名错误/跨职业候选 | 部分（别名/描述/效果检索、颜色过滤、返回候选职业提示） | 部分（提示先英文/use search_cards） | 部分（检索计划/实体确认） | 语言/游戏词汇知识不足可能需更强模型或数据 |
| D19/D29 已有证据仍继续检索直到 ROUND_LIMIT | 部分（工具结果更精炼、明确已足够信息字段） | 是（停止/综合协议、回答模板、预算意识） | **是（预算是请求前拦截、证据账本、强制 final synthesis）** | 即使更强模型也需编排保障 |
| D19 多次 strategy 返回重复片段/无针对性 | 是（元数据过滤、阈值、score、query 规范化） | 部分（改写查询） | 部分（限制策略重复查询） | 检索本身不依赖生成模型 |
| D01 D 结果与答案自相矛盾、补数（Nunchaku）、D04 D 过度外推 | 部分（返回紧凑高亮证据、强制引用） | **是（证据边界、结构化回答、unknown 标注、引用检查）** | 部分（最终合成时只给证据、校验引用） | 复杂推理/遵循性可能需更强模型，但先排除 Prompt/编排 |
| D29 A / D04 A 超时、D19 A LENGTH、大量 reasoning | 不适用 | 部分（要求短答案/先结论；减少输入噪声） | 是（超时/重试/预算、降级策略、流式/取消） | **需先排查请求层参数**：timeout、maxRetries、reasoning/thinking 控制、max tokens 语义；若配置正确后仍持续超时，再比较模型 |
| D01 B / D19 B_FULL 给出“信息不足”或截断 | 部分（工具数据/证据注入更全） | 部分（回答长度预算） | 是（证据注入格式/长度控制） | 不一定 |
| D34/D45 多轮/STS2 策略 | 需数据/工具扩展 | 需会话 Prompt | 需 Session | 非本轮六题范围 |

**结论（谨慎）**：
- **当前最确定的瓶颈不是“模型不够强”**，而是 (1) 编排没有预算与最终合成；(2) 检索不收敛/上下文与输出长度失控；(3) 请求层未控制 reasoning/timeout 且评估未隔离这些因素；(4) 工具契约/数据缺口放大模型错误。
- **模型能力可能是残余瓶颈**：在修复上述问题后，若仍出现同样的长推理超时、工具参数错误或证据自相矛盾，再设计受控模型对比（同 Prompt/工具/预算/题集/重复采样）。当前不应擅自换模型或宣称模型不足。只有当给定**相同、充分、紧凑证据与相同生成预算**后仍反复发生条件推理错误、误读或指令违背，才有理由开展另行授权的模型对照。

---

## 7. 根因分类

| 编号 | 根因 | 证据（F/I） | 层级 | 置信度 | 对 EXP-001 失败的解释力 |
|---|---|---|---|---|---|
| RC-1 | Agent Loop 没有预算的终止、没有最终合成协议；轮数上限在请求后才检查 | 5/26 ROUND_LIMIT；D19 D 31 调用/R6 skipped；D29 D 17 调用/R6 6 skipped；`AgentService.java:86-97` | 编排 | **高** | 直接解释 5 条 ROUND_LIMIT；也解释额外模型请求成本 |
| RC-2 | 检索收敛与上下文治理缺失：允许每轮无限 Tool Call、无证据充分性判断、无跨工具查询缓存、结果原样累积；RepeatGuard 仅精确单调用 | D19 D 25×search_cards + 3×strategy；D29 C 10/22 空结果；D01 D 6/12 空结果；RepeatGuard batch reset；input tokens 2380→7667 | 编排/Prompt/上下文 | **高** | 导致工具调用/上下文/耗时膨胀，间接导致 ROUND_LIMIT/超时；也是答案质量风险 |
| RC-3 | 模型请求可靠性不足：未控制 reasoning/timeout/retry；超时与大输出直接使题目失败或截断 | 5 条超时均为 ERROR；B8 D29 A 82.9s/7,850 reasoning；D19 B_FULL 53s/5,459 reasoning；D04 A 60s/120s 都超时；50/88 output>512；6 LENGTH | 客户端配置/Provider/模型行为 | **中高**（观察事实高；“根因是模型还是配置”为中） | 直接解释 5/26 失败；影响所有变体的可用性 |
| RC-4 | Prompt/回答契约缺证据边界、停止规则、任务型输出与长度约束；未检查 finishReason/截断 | D04 C/D 无数据却断言商店行为；D01 D 与 Coffee Dripper 矛盾并给 Nunchaku 补次数；C_MINIMAL 去掉规则后 D29 C 用显示名；D19 A LENGTH 仍被记为 ANSWER；Prompt 无 stop/budget/answer contract（`AgentService.java:59-70`） | Prompt/Context/输出校验 | **高** | 解释 D04 的错误答案、D01 证据使用错误、D29 C 的工具误用；放大 RC-1/RC-2 |
| RC-5 | 工具 Schema/返回/错误契约不一致：ID vs 显示名、跨代 target 枚举、空结果/错误无提示、返回冗长暴露底层字段 | D29 C 10 found=false；D29 D filter 0 & 跨职业候选；D19 D 缺 locale；D19 C 2 次无效 get_card；Archive 返回 source+zh 嵌套 | 工具 | **高** | 解释 D29/ D19 部分浪费调用与上下文；单独修不能解决 ROUND_LIMIT/超时 |
| RC-6 | 数据/知识缺口与访问断层：商店行为、能量规则不存在；mechanics.json 未接入；怪物 zh 招式空；策略语料 50 条短片段、无 Reptomancer 专属/完整 build；部分相关片段未入 top3 | D04 工具只返回遗物描述；D01 Energy 关键词空；`mechanics.json` 未被读取；D29 语料词频 `拜蛇`=0/`召唤`=0；STS1 zh 升级描述 91/359；D19 库内 011–013 未命中 | 数据/知识库/工具接入 | **高**（缺口事实）/中（对 D19/D29 的影响边界） | 直接解释 D04 无法答对、D01 缺少规则；对 D19/D29 是质量上限约束，但不是 ROUND_LIMIT 直接原因 |
| RC-7 | 评测设计不足：26 条非独立、6 题单次采样、失败/污染/重试混杂、无重复、无离线 replay、人工评分未完成 | 归档统计；5 替换行；B8 预算中止；各变体请求条件不同 | 评测方法 | **高** | 不直接造成产品失败，但导致无法可靠比较 A/B/C/D 与量化优化收益；限制结论外推 |
| RC-8 | 残余模型行为：长题推理超时、工具参数偶发错误、自相矛盾/过度外推/补数/改写实体 | 观察事实：D29 A 82.9s/7850 reasoning；D19 A 事实错误；D01 D 矛盾+Nunchaku；D19 D R4 缺 locale；D29 改写“大头”为史莱姆首领/守卫者 | 模型/Provider | **中/未知** | 可能在修复 RC-1~RC-6 后仍部分存在；需受控多模型/参数实验才能归因 |

**不是主要根因的事项**
- **不是“模型检索失败/数据完全不存在”**：D19/D29 的卡牌/怪物/策略证据足以支撑 rubric 最低要求；D41/D43 在少量工具下成功。
- **不是“停止条件解决一切”**：D04 A、D19 B_FULL、D29 A/B_FULL/B_FIRST2 根本没有工具循环仍超时；D04 停止很快仍答错。
- **不是“所有问题都是 locale 参数写错”**：D29 的 zh 查英文名成功，失败主因是 ID/显示名、代际 target、实体改写与语料缺口。
- **不是“单次工具调用失败导致整体失败”**：`EXECUTED` 中包含的空结果/错误 JSON 没有抛异常；它们是放大因素而非唯一原因。

---

## 8. P0 / P1 / P2 优先级

### 8.1 总览

| 优先级/编号 | 问题 | 根因 | 预期收益 | 难度 |
|---|---|---|---|---|
| **P0-1** | Loop 无预算与强制合成协议 | RC-1 | 消除 ROUND_LIMIT 死局；保证有答案或明确证据不足答案；控制请求成本 | 中 |
| **P0-2** | 检索/上下文不收敛（无证据账本、无增量停止、无结果压缩/去重） | RC-2 | 显著减少工具调用/上下文/tokens；为 Prompt 与工具修复提供控制面 | 中 |
| **P0-3** | 模型请求超时/长度/推理控制缺失 | RC-3 | 降低 5/26 超时与 LENGTH 截断；让评测结果可用 | 中 |
| **P0-4** | 工具契约与实体/枚举失真（ID vs 显示名、跨代 target、空结果恢复） | RC-5 | 直接阻断 D29 类高频错误扩散 | 中 |
| **P0-5** | 无依据主张与截断/伪完成（证据边界、finishReason 检查） | RC-4 | 修复 D04 类无数据断言、D01 补数/矛盾、LENGTH 冒充 ANSWER | 中 |
| **P1-6** | 定向数据/知识库补齐与 `mechanics` 接入 | RC-6 | 修复 D04/D01 数据不存在；提高 D19/D29 策略证据质量 | 中 |
| **P1-7** | 评测与离线 Replay 方法重构 | RC-7 | 使 V2 验证可复现、避免把随机性/样本不足当结论 | 小-中 |
| **P1-8** | 运行可靠性与可观测性（归档预检、错误口径、预算记账） | RC-3/RC-2 | 减少配置型失败、让失败可解释 | 中 |
| **P2-9** | 多轮会话/Session（D45 等） | 功能缺口 | 非本次六题主因；后续产品需求 | 中 |
| **P2-10** | 残余模型能力验证（受控多模型对比） | RC-8 | 只有在 P0/P1 完成后才有归因价值 | 中-高 |
| **不做** | 增加更多实体工具/多 Agent/换模型/重建 RAG/复杂语义去重/盲目扩库 | — | 当前无证据支持，收益低或风险高 | — |

### 8.2 逐项详情（每项 10 个字段）

#### P0-1 Agent Loop 预算、停止与最终合成协议

1. **问题描述**：`MAX_TOOL_ROUNDS=5` 只限制工具执行轮，且在第 6 次模型请求返回后才判断；到限直接返回固定文案，无强制最终合成；每轮 Tool Call 数量无上限。
2. **真实证据**：`AgentService.java:86-97`；D01 C、D19 C/D、D29 C/D 共 5 条 ROUND_LIMIT；D19 D R4 单轮 10 个 Tool Call、R6 2 个 skipped；D29 D R6 6 个 skipped；D29 C R6 4 个 skipped。
3. **根因判断**：Loop 控制权完全交给模型的“是否返回 Tool Call”，Java 缺少请求前预算与状态机；上限检查位置错误。
4. **根因判断置信度**：**高**。
5. **影响范围**：所有多跳/开放题、所有工具调用；成本与失败率。
6. **推荐学习技术**：ReAct/工具调用循环设计、有限状态机、Tool Budget/Deadline、Finalization/Synthesis 阶段、JUnit 假模型测试。
7. **推荐解决方案**：
   - 区分并记录 `maxModelRequests`（含最终合成保留 1 次）、`maxToolRounds`、`maxToolCallsPerRound`、`maxTotalToolCalls`、`timeBudget`/`tokenBudget`；
   - 每次调用模型**前**检查预算；预留最后一次合成请求；
   - 达到预算/重复/无增量阈值时进入 `FinalSynthesis`：不带 tools（或禁用 tool choice）要求基于已有证据回答，明确未知部分；不允许再发起工具请求；
   - 停止原因枚举：`ANSWER`、`EVIDENCE_SYNTHESIS`、`BUDGET_SYNTHESIS`、`REPEAT_LIMIT`、`MODEL_TIMEOUT`、`MODEL_ERROR`；固定文案不再用于正常终态；
   - 对最终答案做空值/非空检查，失败则重试或报错。
8. **涉及代码文件**：`src/main/java/com/spire/agent/agent/AgentService.java`、`src/main/java/com/spire/agent/service/AgentTrace.java`、`src/test/java/com/spire/agent/AgentServiceTests.java`、`Exp001LiveTests.java`（评测侧同步）。
9. **预计实施难度**：**中**（核心逻辑集中，但需要重写 Loop 状态机并适配测试/评测；单人改造与回归成本估计为高）。
10. **如何验证优化有效**：
    - 离线 mock 测试：第 6 个响应仍含工具 → 只发生一次 FinalSynthesis 请求（无 tools），工具不再执行；单轮 10 个调用 → 截断/拒绝策略明确；预算耗尽时部分答案可返回；
    - 历史 Trace Replay：对 D01/D19/D29 的 5 条 ROUND_LIMIT 输入回放，验证不再出现“零答案”终态，且请求数不超预算；D41 不多一轮；
    - 最终 EXP-002：ROUND_LIMIT=0（或仅因真实模型错误），所有六题有可直接评估的最终回答。

#### P0-2 检索收敛、证据账本与上下文治理

1. **问题描述**：模型可以无界扩搜；每轮调用数无上限；结果无证据状态/增量指标；RepeatGuard 仅覆盖单调用 `get_card/search_cards` 精确参数；所有工具结果原样进入 history，上下文线性膨胀。
2. **真实证据**：D19 D 31 次执行（25 search_cards + 3 strategy + 3 relics），R3 后已有足够 rubric 证据仍查到 R6；D29 C 10/22 次 `found=false`，D29 D 2 次空 + filter 0；D01 D 6/12 空；D19 D input 2,380→7,667 tokens / 8,599→31,152 bytes；RepeatGuard 在 D01/D19/D29 所有 batch 轮均 `reset()`（`RepeatGuard.java:24-27`）；最终没有 REUSED/REPEAT_LIMIT。
3. **根因判断**：缺失“证据状态机 + 查询归一化缓存 + 增量判断 + 停止策略”；工具输出没有为 LLM 做压缩/结构化；RepeatGuard 设计边界过窄。
4. **根因判断置信度**：**高**。
5. **影响范围**：工具调用成本、模型延迟/token、答案截断风险、ROUND_LIMIT 概率、上下文中的无关噪声。
6. **推荐学习技术**：Context Engineering、Tool Result Normalization/Compaction、Query Cache/Dedup、Evidence Ledger、增量停止启发式、模型上下文预算估算。
7. **推荐解决方案**：
   - 引入 `EvidenceLedger`：键为规范化查询（如 `(tool, gameCode, normalized keyword/target/args)`，名称大小写/显示名→实体 ID 归一），记录 `status=OK|EMPTY|ERROR|UNAVAILABLE`、结果摘要/引用 ID/大小/轮次；
   - 同一查询再次出现返回缓存并标记 `REUSED`（不占工具执行），跨工具同实体同字段结果可复用，但保留工具语义；空成功结果可缓存，错误按类型处理；
   - 每轮/总计工具调用上限（离线试验起点可设：单轮 ≤3–4、累计 ≤9、工具轮 ≤4、逻辑请求 ≤6 且预留末次合成；数值由 Replay 校准，不能从 6 题推出最优值）；
   - 规则化停止信号：连续 2 轮无新增实体/新增有效字段，或本轮全部 EMPTY/ERROR/REUSED，或达到策略/实体证据目标，或关键缺口已填/预算临界 → 进入合成；
   - 工具返回归一化为紧凑 envelope（见 P0-4），对 LLM 只提供必要字段 + 证据引用（如 `[relic:ANCHOR]`/`[card:WHIRLWIND]`/`[strategy:ic-008]`），原始数据只存 Trace/服务器侧；对长列表摘要化（数量 + Top-N + ID），压缩时保持 assistant/tool 配对；
   - RepeatGuard 升级为通用 `tool call policy`（保留现有精确复用测试，扩展 batch/other tools/entity keys）。
8. **涉及代码文件**：`AgentService.java`、`RepeatGuard.java`、`AgentTrace.java`、各 `tool/*.java`（返回规范化）、`StrategyTool.java`、`ToolRegistry.java`；新增支持类可由 `AgentService`/`service` 包承载。
9. **预计实施难度**：**中**。
10. **如何验证优化有效**：
    - 单测：batch 中重复调用被复用；连续空结果触发停止；超过单轮 cap 的行为；context bytes/token 增长上限；
    - 历史 Trace Replay：对 D19/D29/D01 执行“确定性工具回放 + 模拟决策”，比较工具数/上下文 bytes/是否能在预算内得到证据；离线人工核对被截断的调用是否均为低价值；
    - EXP-002：D19/D29 工具调用数下降且能产出最终答案，答案仍满足 rubric。

#### P0-3 模型请求可靠性：超时、重试、输出与 reasoning 控制

1. **问题描述**：5/26 最终失败为超时；50/88 请求输出超 512，6 次 `finishReason=LENGTH`；长 reasoning 不受 `maxOutputTokens` 约束；生产 client 默认 `maxRetries=2` 且无显式 timeout/reasoning 配置，行为与 EXP-001 不一致。
2. **真实证据**：`FINAL_REPORT.md`；B8 D29 A 120s 重试 82.9s、input 85、output 8,363、reasoning 7,850、LENGTH；B8 D19 B_FULL 53.0s、output 5,972、reasoning 5,459、LENGTH；D04 A 60s 与 120s 均超时；D19 D R4 output 1,434/reasoning 920、LENGTH；D19 C R4 output 3,858、LENGTH；`LangChainClient.java:30-39`。
3. **根因判断**：请求侧未显式管理 timeout/retry/thinking budget/output cap；provider 对 reasoning tokens 的计量/控制方式与项目假设不一致；模型在开放题上产生超长推理。
4. **根因判断置信度**：**中高**（超时与长度事实置信度高；具体是 provider 配置还是模型固有行为为中等/未知）。
5. **影响范围**：全部变体（包括无工具 A/B）；D04/D19/D29；所有长答案/策略题。
6. **推荐学习技术**：OpenAI-compatible Chat Completions 超时/重试/幂等、reasoning/thinking 参数（Qwen/DashScope 文档）、max_tokens 语义、finish_reason 处理、降级/超时错误分类、可观测性（请求级 telemetry）。
7. **推荐解决方案**：
   - 查证并显式配置 provider 支持的 reasoning/thinking 开关或预算（如 `enable_thinking=false` / thinking budget，**仅依据实际文档与本地测试，不凭猜测硬编码**）；
   - 为 client 设显式 connect/read timeout、有限重试（建议 maxRetries=0 或 1，重试由编排层按幂等策略处理并记录每次尝试），避免 60s×3 的隐性放大；
   - 明确 `maxOutputTokens` 行为验证：用本地 stub/小请求确认 provider 是否只限制 visible output、reasoning 是否计入 outputTokens；在 Trace 中记录 `finishReason`、reasoning tokens、provider 尝试次数；
   - 回答契约加长度上限（先结论、后依据、最多 N 条）；对超时/截断返回结构化错误或降级为更短提示/合成请求；
   - 最终实验固定同一 timeout/retry/reasoning 配置，不再用 60s 默认值与 120s 重试混跑比较。
8. **涉及代码文件**：`src/main/java/com/spire/agent/client/LangChainClient.java`、`src/test/java/com/spire/agent/service/Exp001LiveTests.java`、`AgentService.java`、`AgentTrace.java`；可新增配置项到 `application.properties`（V2 阶段）。
9. **预计实施难度**：**中**（需要 provider 文档核对与实验验证）。
10. **如何验证优化有效**：
    - 用本地 mock HTTP server/JDK `HttpServer` 测 timeout/重试/异常路径（不调用真实模型）；
    - EXP-002 中统计超时率、`LENGTH` 比例、平均/P95 延迟、每次请求 reasoning tokens/visible output；
    - 如果启用 reasoning 开关/预算，需做小规模 A/B（相同六题，仅改该配置）后再纳入正式评测。

#### P0-4 工具 Schema、实体解析与返回契约重构

1. **问题描述**：`get_card` 严格要求 externalId 但 `NOT_FOUND` 无提示；`filter_cards.target` 自由字符串跨代枚举导致 0 结果；`search_cards` 不能按 color 过滤导致跨职业候选；空结果/错误/成功不可区分；返回包含底层字段且嵌套冗长；错误契约不统一；问题改写（大头→史莱姆首领/守卫者、Reptomancer 写成第二层精英）未被保留/纠正。
2. **真实证据**：D29 C **8 次** `get_card` 显示名 found=false，总计 10 次；D29 D `filter_cards(target=AllEnemies)` total=0；D29 D `search_cards("碰撞")` 返回 Watcher BOWLINGBASH、`Reinforced Body` 返回 Defect、`Impatience` 返回 Colorless；D19 D 缺 locale `INVALID_ARGUMENT`；D19 C 2 次无效 `get_card`；`CardDetailTool.java:44-97`、`CardFilterTool.java:84-104`、`ArchiveTools.java:58-107`、`StrategyTool.java:57-84`。
3. **根因判断**：工具 Schema 设计以数据库列/原始字段为中心，而非以模型可正确使用和可恢复为中心；错误与空结果没有 envelope/提示；实体/别名解析缺失。
4. **根因判断置信度**：**高**（契约泄漏）；改写动机/模型为何改写为 **U**。
5. **影响范围**：D29 部分（工具参数/恢复）、D01（空关键词扩散）、D19（冗余详情/大列表）、所有工具调用的 token/延迟。
6. **推荐学习技术**：Tool/Function Calling 设计、JSON Schema/Enum、API Error Taxonomy、实体解析/别名表、Prompt-Tool Schema 协同、结果压缩/字段投影。
7. **推荐解决方案**：
   - 统一 `ToolResult` envelope：`{status: "OK"|"EMPTY"|"NOT_FOUND"|"INVALID_ARGUMENT"|"UNAVAILABLE", data, hint, retryable}`（LLM 可见），同时保留原始结果到 Trace；
   - `get_card`：`NOT_FOUND` 返回 `hint`（“若传入显示名请先 search_cards 确认 externalId”）与候选（若可低成本）；Schema 明确 “externalId 示例：WHIRLWIND，不是 ‘Whirlwind’ 显示名”；精确 ID 不静默改写，同名返回候选消歧；
   - `filter_cards`：`target` 按代提供枚举/规范化值（如 `ALL_ENEMIES` → STS1 `AllEnemy` / STS2 `AllEnemies`），对 0 结果返回有效值提示；暴露 `costCode` 的语义说明或隐藏为可选高层参数；限制默认 limit 更小（如 20）；
   - `search_cards`：增加可选 `color` 过滤；空结果返回建议（检查语言/改用英文/使用 search_strategy/filter）；增加名称归一化/别名（少量维护）；提供 displayLocale 与输入语言自动识别（若实现可行）；
   - `ArchiveTools`：返回精简投影（保留 id/name/zh/key fields/moves 必要字段），缺失翻译显式 `translationMissing=true`；不返回无关 image/flavor/internal；统一错误 message；
   - `StrategyTool`：元数据过滤（topic/entity/game/character/locale），返回 `score`、`evidenceKind`、`scope`，无命中返回 `EMPTY` 而非随机 top3；错误带 message；
   - 工具层统一异常分类；`ToolRegistry` 可增加 Schema 级预校验（可选）；问题文本中的实体改写应保留原题并可确认，不用模型补写替代用户事实。
8. **涉及代码文件**：`src/main/java/com/spire/agent/tool/CardDetailTool.java`、`CardFilterTool.java`、`CardSearchTool.java`、`ArchiveTools.java`、`StrategyTool.java`、`ToolRegistry.java`、`AgentTool.java`、相关 `service/*`/`repository/*` 及测试（`CardToolContractTests`、`ArchiveToolsOfflineTests`、`StrategyToolTests` 等）。
9. **预计实施难度**：**中**。
10. **如何验证优化有效**：
    - 工具契约单测覆盖：显示名调 get_card 的 hint/candidate；STS1/STS2 target 映射；空结果；所有错误 envelope；字段裁剪后仍包含 rubric 所需字段；跨职业候选不得自动采用；
    - 用历史 Trace Replay 验证 D29 C/D 类参数错误不再产生大段空结果或无意义扩散；
    - EXP-002 统计空结果/参数错误调用占比下降，且答案关键事实保持正确。

#### P0-5 Prompt/任务契约、证据边界与截断/伪完成检查

1. **问题描述**：System Prompt 只有一般性规则，没有任务分类、停止条件、回答格式、长度预算、证据引用/未知标注协议；模型在无数据处自信外推（D04）、与工具结果自相矛盾/补数（D01）；`LENGTH` 截断答案被直接记为 `ANSWER`（D19 A）；没有关键主张与来源绑定检查。
2. **真实证据**：`AgentService.java:59-70,91-94`（无 stop/budget/format/finishReason 条款）；D04 D 写 “shop won't offer potions at all” 且自认数据未覆盖；D04 C 同；D01 D 写 “no relic permanently increases it” 却列出 Coffee Dripper，并给 Nunchaku 补“每 3 次”；D29 C（去掉规则的 MINIMAL）把显示名当 ID；D19 A 为 `finishReason=LENGTH` 仍 ANSWER 且多条无工具事实错误。
3. **根因判断**：Prompt 没有把“数据边界/停止/输出任务”编码为可执行行为；服务端缺少对截断、空文本、关键格式/引用的约束。
4. **根因判断置信度**：**高**（证据直接；但 Prompt 单独能改善多少需离线/小样本验证）。
5. **影响范围**：所有回答的事实可靠性、长度/延迟、工具调用收敛、D04/D01/D19/D29。
6. **推荐学习技术**：Prompt Engineering、结构化输出/回答模板、任务型 Prompt、证据引用与 self-check、Context Engineering、Prompt 版本管理。
7. **推荐解决方案**：
   - 将 Prompt 拆为版本化资源（system/base + task/fact + task/strategy + task/insufficient + final-synthesis-only），避免 Java 内联长文本；
   - 明确协议：① 先判定任务类型与版本歧义；② 事实题最多 1–2 次定向查询；③ 策略题先用 `search_strategy`，只核验 ≤K 张关键牌，禁止逐张验证所有提及卡牌，只需一条可行路线 + 联动 + 启动/过渡缺口；④ 战斗题需威胁、选牌与开场取舍，不输出固定安全数值/行动脚本；⑤ 获得足够证据或达到预算即停止并合成；⑥ 任何未被本次工具返回支持的实现/UI/规则/数字必须标注“数据未覆盖/未知”，不得补数；⑦ 最终输出按“结论—证据依据（含实体 ID/来源 id）—缺口/追问”组织，长度受控；
   - 对最终合成使用禁用工具的专用 Prompt，并给出证据摘要列表（来自 EvidenceLedger）；服务端可检查回答是否包含必需引用/是否为空/是否 `finishReason=LENGTH`（截断单独归类，不冒充完整 ANSWER），语义是否蕴含仍交人工抽查。
8. **涉及代码文件**：`AgentService.java`（Prompt 外置/输出检查）、新增 `src/main/resources/prompts/`（V2 阶段允许）、`AgentTrace.java`（记录 promptVersion/内容状态）、`LangChainClient.java`、`Exp001LiveTests.java`。
9. **预计实施难度**：**中**（单独改 Prompt 为小–中；加截断检查与引用校验为中）。
10. **如何验证优化有效**：
    - 离线：用夹具验证缺数字（Nunchaku）、缺交易规则（Sozu）、截断（LENGTH）均不能判完整通过；Prompt 加载/版本记录/最终合成禁用工具单测；
    - EXP-002：D04 是否明确“只知不能获得，商店行为未知”；D01 是否不再与 Coffee Dripper 冲突/不再补 Nunchaku 次数；D19/D29 是否在预算内给出有引用、有条件、长度受控的答案。

#### P1-6 定向数据/知识库补齐与 `mechanics` 接入

1. **问题描述**：D04 商店购买行为无数据；D01 能量规则/上限无有效数据；`mechanics.json` 存在但无工具读取；D29 怪物中文招式名为空、缺行为规则；策略语料仅 50 条短摘要、3 来源/6 URL、无 Ironclad 完整 build 与 Reptomancer/Dagger 专属条目；D19 力量片段未入 top3。
2. **真实证据**：`spire-archive/data/sts1/mechanics.json` 含 ascension/map_rooms/core_concepts/orbs/stances 但 `ArchiveTools.java:28-31` 未注册读取；ENERGY core_concept 描述仅 “Not enough Energy.”；`keywords.json` 48 条无 ENERGY；D29 search_monsters 返回 zh.move_names=[""]；corpus term 统计：`拜蛇`=0、`召唤`=0、`旋风斩`=0、`匕首`仅命中无关的“仪式匕首”ic-038；D19 strategy 三次查询结果重复 ic-014/ic-008/ic-019，而库内 ic-011–013 力量联动未进前三。
3. **根因判断**：数据治理未按 Agent 任务需求建模；部分规则只存在于游戏实现/网页，不在归档；策略语料为“可追溯短证据”，不是完整决策知识库；检索缺少元数据/查询策略。
4. **根因判断置信度**：**高**（缺口事实）/ **中**（每项缺口对最终答案贡献的权重）。
5. **影响范围**：D04（无法回答 rubric 2/3）、D01（缺少规则依据）、D19/D29（策略质量上限）、STS2/其他角色问题。
6. **推荐学习技术**：知识建模/数据契约、检索评估（Hit@K/MRR、Recall@K、无相关文档比例）、元数据过滤、RAG 语料治理、版本化知识条目与 provenance。
7. **推荐解决方案（定向、非盲目扩库）**：
   - 规则数据：将 `mechanics.json` 接入（可扩展现有 `search_keywords` 或新增轻量 `get_mechanics`/`search_rules`，但不要同时增加多个重复工具）；补充 D01 能量规则与 D04 商店购买规则的人工可核验条目，必须带版本/来源/适用范围（如游戏源码位置或版本说明），并明确这些是“机制规则”，与策略建议分开；评分文本不得直接入库；
   - 归档数据：补齐 STS1 怪物 zh 招式翻译（至少 D29 相关 Reptomancer/Dagger）；若字段不存在（行为权重/冷却/召唤数量），在返回中明确 “数据未提供”，不要编造；
   - 策略语料：先做离线检索评估（用 D19/D29 真实问法，按中英文/直接问法/改写分层），再补 15–30 条有来源/条件/反例的条目，覆盖 Ironclad 主流路线（Strength/Exhaust/Block）与 Act 2/3 精英（Reptomancer/Dagger 对策），保持短证据 + 元数据；每条必须可回源、标注适用版本/难度/前提；不要把胜率/未验证结论当事实；
   - 检索：为策略条目增加 `topic/entities/conditions/gameCode/character` 元数据，在向量检索前过滤；加相似度阈值/空结果；D19 可用英文问题或中文改写后检索（检索 query 规范化），但以离线评估决定是否值得做，不先引入新向量库。
8. **涉及代码文件**：`ArchiveTools.java`、`StrategyTool.java`、`src/main/resources` 配置、V2 知识数据文件（如 `docs`/`knowledge` 或现有 corpus 新版本），不在本轮修改；测试 `ArchiveToolsOfflineTests`、`StrategyToolTests`、新增离线 retrieval tests。
9. **预计实施难度**：**中**（内容 curation 占主要时间）。
10. **如何验证优化有效**：
    - 离线：D01/D04/D29 相关查询逐个验证返回条目覆盖；D19/D29 用固定离线 query 集测 Hit@3/MRR/无相关文档比例与人工标注（另建小集合，保留未调参题，不能只用现有 15 题调参）；补数据前不得用测试题标签调参；
    - 单元：mechanics/关键词检索命中、缺失翻译标注；
    - EXP-002：D04 是否基于规则条目回答“不扣金/仍显示但拦截/提示”并正确引用；D29 是否得到 Reptomancer 对策证据且不编造行为数据。

#### P1-7 评测设计与历史 Trace Replay

1. **问题描述**：EXP-001 样本小、变体非完整配对、原始/重跑/重试条件混杂、无重复采样；26 条不是独立样本；没有离线 replay 工具把“编排改动”与“模型随机性”隔离；人工评分未完成全部 rubric；预算拒绝与已发请求超时混记风险。
2. **真实证据**：26 条分布；5 条替换记录；B8 预算拒绝/中止；D04/D19/D29 单次运行；原始运行 5 条被 `ARCHIVE_UNAVAILABLE` 污染（18 次实际返回）；B8 的 D29 B_FULL 无记录；`final-review-bundle` 记录完整性但无重复样本。
3. **根因判断**：实验方法为探索性，不是确认性；缺少“先离线验证、集中改造、再做一次完整真实评测”的流程。
4. **根因判断置信度**：**高**。
5. **影响范围**：所有优化决策的可信度、V2 验收与外推。
6. **推荐学习技术**：实验设计（配对/重复/基线/版本锁定）、测试金字塔/集成测试、Trace Replay/Mock LLM、离线评估与人工 rubric、成本/延迟指标。
7. **推荐解决方案**：
   - 保留 EXP-001 原始 26 条作为历史证据；为 V2 建立离线 `ReplayHarness`：固定问题 + 固定工具回放数据（来自历史 Trace 或离线 fixture）+ 脚本化模型响应，验证 Loop 预算、停止、合成、去重、错误恢复、上下文上限；
   - 评测协议固定：版本化 Prompt/Tool/Data/Model 配置；报告每个 case 的状态、reason、模型请求数、工具调用数、tokens、reasoning、耗时、最终答案与人工 rubric；分别记录模型 finishReason、业务终态、工具执行/内容状态、首个可答轮、预算余额、引用 ID；
   - 最终真实评测只用六道基线题做回归/验收（不是统计基准），先 1 次完整运行；若出现单点结果差异/超时，只对差异题用相同配置做预先批准的重复，不事后随意加跑；重复不覆盖原记录；
   - 不把“调用少”单独当成功标准；配对看答案质量、证据支持、未知标注、成本/延迟；不得把历史下一条回答冒充 V2 输出。
8. **涉及代码文件**：`eval/exp001/*`、`eval/runner/*`、`src/test/java/com/spire/agent/service/Exp001LiveTests.java`（V2 可新增 `Exp002LiveTests` 或参数化；本轮不修改）。
9. **预计实施难度**：**小–中**。
10. **如何验证优化有效**：
    - 离线 replay 全部通过且无工具/模型调用；
    - 真实评测报告可复现（相同 raw SHA/header/版本号）、每条 rubric 有人工评审记录；失败均保留原始错误，不用重跑覆盖原结果；计数守恒（请求、工具执行/跳过/拒绝分开）；
    - 结论中明确“六题探索性验收，不是统计显著性或线上胜率”。

#### P1-8 运行可靠性与可观测性（归档预检、错误口径、预算记账）

1. **问题描述**：原始运行 5 条被 `ARCHIVE_UNAVAILABLE` 污染（18 次实际返回）；`ArchiveTools`/`StrategyTool` 将配置/解析/运行异常吞成统一错误码；实验预算在请求后记账、拒绝与已发请求超时容易混记；生产/实验 client 配置不一致；Trace 缺预算余额/错误分类/结果状态。
2. **真实证据**：`contamination_records.json`；`ArchiveTools.java:105-107`；`StrategyTool.java:78-85`；`integrity_check.json` notes；`Exp001LiveTests.java` Budget.reserve/recordUsage 顺序；B8 累计 output 14,335 > 6,000 拒绝 D29 B_FULL；`LangChainClient.java:30-39`。
3. **根因判断**：缺少启动预检/健康检查与统一错误分类；预算与请求记录口径不严；Trace 字段不足。
4. **根因判断置信度**：**高**（现象/口径）；具体网络/配置根因 **U**。
5. **影响范围**：复现性、评测有效性、线上可维护性。
6. **推荐学习技术**：可观测性（structured tracing/metrics）、fail-fast 配置校验、错误分类与重试策略、隔离测试夹具。
7. **推荐解决方案**：启动时校验数据目录/语料/缓存与向量维度并打印版本哈希；分别记录 `ARCHIVE_UNAVAILABLE` 的路径/解析原因（日志与 Trace）；区分预算拒绝（未发请求）与已发请求超时；Trace v2 记录预算 used/remaining、错误码、结果状态、hint；生产与评测共用可配置的 timeout/retry 配置并记录实际值。
8. **涉及代码文件**：`ArchiveTools.java`、`StrategyTool.java`、`LangChainClient.java`、`AgentTrace.java`、`Exp001LiveTests.java`。
9. **预计实施难度**：**中**。
10. **如何验证优化有效**：损坏夹具/缺失目录启动预检失败且错误可区分；mock 超时不覆盖首次记录；预算与请求计数守恒；相同配置下 Trace 可复现。

#### P2-9 多轮 Session/历史会话

1. **问题描述**：生产 `AgentService` 每次新建 messages；D45 等多轮题在评测 runner 中标记 `UNSUPPORTED_HISTORY`，无法验证跨轮事实保留/纠正。
2. **真实证据**：`AgentService.java:55-58`；`eval/diagnosis-baseline-20261219090204.md` D45；`DevRun`/`DevLiveTests` 默认不支持 history。
3. **根因判断**：当前产品只做单轮 chat，没有 Session 抽象；这是功能范围而非 EXP-001 六题失败根因。
4. **根因判断置信度**：**高**。
5. **影响范围**：dev-v1 的多轮题（D31–D40、D45 等）；不影响 D01/D04/D19/D29/D41/D43 单轮结论。
6. **推荐学习技术**：Conversation State/Session 管理、上下文压缩、记忆范围与事实纠正、多轮 trace。
7. **推荐解决方案（后续）**：定义 `Session`（有序消息 + 关键事实/证据账本 + 版本），区分“当前局确认事实”与历史覆盖；在 V2 核心循环稳定后再加，不纳入本次 P0/P1。
8. **涉及代码文件**：后续可新增 `SessionService`/`AgentSession`、`AgentService` 入口；本轮不改。
9. **预计实施难度**：**中**。
10. **如何验证**：先用 mock 多轮会话与事实纠正测试（如 D45 三问：准备背包→纠正为锚→计算），再做小规模真实模型评测；不要用当前 `UNSUPPORTED_HISTORY` 作为模型质量指标。

#### P2-10 残余模型能力验证（受控对比）

1. **问题描述**：在修复编排/请求配置后，若仍有长推理超时、工具参数错误、答案自相矛盾，需判断是否是模型能力瓶颈。
2. **真实证据**：本轮观察到 D29 A 120s 仍 LENGTH/7850 reasoning、D19 A 事实错误、D01 D 矛盾+Nunchaku 补数；但无多模型对比、无重复采样，且请求参数未受控，不能归因。
3. **根因判断**：U（未知）；可能为模型能力，也可能是配置/Prompt/数据。
4. **根因判断置信度**：**低/未知**（作为“模型不足”的归因）。
5. **影响范围**：若确认才影响模型选择。
6. **推荐学习技术**：LLM 评测方法、配对比较、置信区间、能力探针（工具调用准确率、指令遵循、长上下文）。
7. **推荐解决方案**：仅在 P0/P1 完成后，固定同一 Prompt/工具/预算/数据/题集，对候选模型做小型受控对比；优先比较同系列模型参数（thinking 开关/预算）而非直接换模型；报告样本量限制；不要擅自调用其他模型（本轮未做）。
8. **涉及代码文件**：评测 runner 配置；不改生产逻辑。
9. **预计实施难度**：**中–高**。
10. **如何验证**：确认在相同预算下工具参数错误率、超时率、答案证据支持率、人工 rubric 分数的差异；若差异不显著，不更换模型。

---

## 9. V2 推荐架构

### 9.1 目标架构图

```mermaid
flowchart TD
    U[用户问题 / Session] --> API[ChatController<br/>/api/chat/langchain]
    API --> AS[AgentService<br/>编排入口]
    AS --> CB[ContextBuilder<br/>版本化 Prompt + Session 历史 + 证据账本视图]
    CB --> OR[AgentOrchestrator]
    subgraph OR[编排核心]
      BP[BudgetPolicy<br/>maxModelRequests(预留合成) / maxToolCalls / time / tokens]
      SP[StopPolicy<br/>无 Tool Call / 无新增证据 / 重复 / 预算]
      TL[ToolLoop]
      EL[EvidenceLedger<br/>QueryCache + normalized keys + status + summary]
      FG[FinalSynthesisGate<br/>禁用工具，只基于已有证据]
      TR2[TraceRecorder v2]
    end
    OR --> BP --> TL
    TL --> MC[ModelClient<br/>显式 timeout / retries / reasoning config / usage]
    MC --> LLM[Qwen / DashScope]
    TL --> TG[ToolGateway<br/>Schema validate + execute + timeout + error normalize]
    TG --> T[9 existing tools + mechanics/search layer]
    T --> DB[(PostgreSQL)]
    T --> AR[(spire-archive)]
    T --> KB[(versioned strategy corpus + embeddings)]
    TG --> NE[Normalized ToolResultEnvelope<br/>OK/EMPTY/NOT_FOUND/INVALID/UNAVAILABLE + hint]
    NE --> EL
    EL --> SP
    SP -->|可回答| FG
    SP -->|预算/重复/无增量| FG
    FG --> TR2
    TL --> TR2
```

### 9.2 设计要点（与当前架构的差异）

| 主题 | 当前 | V2 |
|---|---|---|
| 循环控制 | `while(true)`；LLM 是否返回 Tool Call 决定一切；上限在响应后检查 | 显式状态机：`PLAN/TOOL_ROUND/EVIDENCE_CHECK/FINAL_SYNTHESIS/DONE/ERROR`；预算是请求前检查；预留 1 次合成请求 |
| 工具调用粒度 | 每轮任意多调用；总轮数 5 | `maxToolCallsPerRound`（离线起点 3–4）+ `maxTotalToolCalls`（起点 9）+ `maxToolRounds`（起点 4）+ 模型请求预算（起点 6，含 1 次合成）；全部配置化并由 Replay 校准 |
| 停止条件 | 仅无 Tool Call / 轮数 / RepeatGuard 精确重复 | 增加 `EVIDENCE_CHECK`：连续两轮无新增所需事实、全 EMPTY/ERROR、重复/预算阈值、关键缺口已填或预算临界；停止后总是进入合成或明确错误 |
| 上下文 | 全文 messages 永久累积，原始 JSON 追加 | `EvidenceLedger` 保存结构化证据 + 紧凑摘要；发送给模型的只包含必要的系统提示、用户问题、最近工具结果摘要与证据引用；保持 assistant/tool 配对；v2 trace 记录上下文统计 |
| 重复/缓存 | RepeatGuard 仅单调用 get_card/search_cards 精确参数 | 通用 `QueryKey(tool, normalized args)` + 单次执行缓存；批次内/跨轮复用；空结果也可缓存但标明 `EMPTY`；错误不缓存/按类型决定重试 |
| 工具返回 | 工具自定义 JSON/错误/异常 | 统一 `ToolResultEnvelope`；`status/hint/retryable/data`；长结果裁剪 + `truncated` 标记；原始结果保存在 Trace |
| 错误恢复 | 无策略；异常中断；空结果交模型猜 | 错误分类：参数错误→提示重试（有上限）；EMPTY→给候选/建议并计入空轮次；UNAVAILABLE→一次有限重试/降级；模型超时→重试/降级或明确返回错误 |
| 提示与输出 | 内联 Prompt，无格式/停止/引用条款；不检查截断 | 版本化 Prompt；任务类型协议；最终合成单独 Prompt；要求引用证据、标注未知、控制长度；服务端检查非空/引用/`finishReason`/是否 LENGTH |
| 模型调用 | 生产 maxRetries=2，无显式 timeout/maxTokens/reasoning；实验另设 | 统一配置：connect/read timeout、maxRetries、maxOutputTokens、reasoning 配置（经文档核实）；记录每次尝试、finishReason、reasoning/output tokens |
| Trace | 进程内对象 + INFO 日志；字段有限 | 结构化 v2：promptVersion/toolVersion/dataVersion、phase、预算 used/remaining、每轮 contextBytes/newEvidence、调用归一化键/状态/errorCode/hint/resultBytes、stopReason、answerSources、内容状态/最终答案校验结果 |
| 数据/工具 | 9 工具直接读原始文件/DB；策略工具仅 1 代 1 职业 | 复用现有 9 工具，先统一契约与精简投影；补 mechanics 入口/效果过滤（P1）与定向语料；不重写数据库/向量架构 |
| 会话 | 无 | P2 再加 Session；V2 先保持单轮 API 兼容层（`chat`/`chatWithTrace`）与原始请求全文路径 |

### 9.3 推荐数据流（一次请求）

1. `ContextBuilder` 生成系统 Prompt（任务类型未定时用通用/路由 Prompt）与用户消息；先检查是否缺少决定性条件（如 D43），缺则允许直接澄清并结束。
2. `ToolLoop` 在预算内调用模型；模型返回 Tool Calls；`ToolGateway` 做 JSON Schema 校验（失败返回 `INVALID_ARGUMENT`，不执行）、执行工具、捕获异常/超时、归一化结果。
3. `EvidenceLedger` 以归一化查询键记录结果、摘要、来源 ID、状态、是否新增；重复调用返回缓存并标记 `REUSED`。
4. `StopPolicy` 检查：无 Tool Calls → `ANSWER`；预算耗尽/无新增证据/达到最大轮次/关键缺口已填 → `FINAL_SYNTHESIS`（若还有预留请求）；否则继续。多余调用按协议逐 ID 返回未执行原因，不伪造成功。
5. `FinalSynthesisGate` 构造仅含“用户问题 + 证据摘要 + 缺口提示”的压缩上下文，调用模型且不提供工具；要求按输出契约回答；服务端记录引用、未知标记、长度、内容状态（完整/部分/未知/失败）。
6. `TraceRecorder v2` 记录全流程；返回答案或结构化错误（区分模型超时/工具不可用/预算耗尽/截断）。不再返回无信息的固定“轮数上限”文案。关闭工具后若仍截断或超时，返回可验证事实摘要或明确失败，禁止无限重试。

### 9.4 保留 / 重构 / 新增 / 暂不引入

| 类别 | 内容 | 理由 |
|---|---|---|
| **保留** | `SpireAgentApplication`、`ChatController` 路由、`LangChainClient`（扩展配置）、`CardService`/`CardRepository`/`CardImporter` 与数据库模型、`ArchiveTools` 数据加载思想、`StrategyTool` 向量检索主干、`ToolRegistry`/`AgentTool` 注册模式、`AgentTrace` 基础字段、现有单测与 EXP-001 归档、`eval/runner` | 这些是稳定的数据/协议基础；不重写已验证的 SQL/向量/归档读取逻辑；保留 assistant/tool 消息配对与 Trace 基础字段 |
| **重构** | `AgentService` 拆分为 `AgentOrchestrator` + `ContextBuilder` + 策略/账本类；`RepeatGuard` 升级为通用查询缓存/调用策略；Prompt 外置为版本化资源；`CardDetailTool`/`CardFilterTool`/`CardSearchTool`/`ArchiveTools`/`StrategyTool` 的 Schema/返回/错误契约；`AgentTrace` 扩展为 v2；`Exp001LiveTests` 的请求配置与记录 | 精确对应 RC-1~RC-5；不改会把预算/停止/响应逻辑继续耦合在单个 `run` 中 |
| **新增** | `BudgetPolicy`、`StopPolicy`、`EvidenceLedger`、`ToolResultEnvelope`、`FinalSynthesisGate`、`PromptRegistry`（或配置加载）、`Trace v2`、`ReplayHarness`（mock LLM + 历史 Trace 回放）；`mechanics` 接入类（可扩展现有工具） | 解决当前缺失的控制面与验证能力；均为 Java 内部类/测试，不引入新外部依赖 |
| **暂不引入** | 多 Agent 编排框架、图数据库、新向量数据库/重排模型、语义去重模型、模型迁移、微调/RL、自动爬虫、额外实体工具堆叠、Session 服务 | 当前无证据证明能解决问题；引入会提高成本/延迟与调试复杂度（详见第 11 节） |

### 9.5 停止规则与发布门槛（补充）

- 停止顺序建议：① 缺决定性条件且有明确追问理由 → 澄清；② 无 Tool Call → 记录 `ANSWER`；③ 预算临界/连续无新增证据/全部空结果/达到轮次/关键缺口已填 → 关闭工具进入综合；④ 综合后仍有截断/超时 → 结构化失败或部分摘要，不冒充完整答案。
- 预算是离线试验起点，不是从六题推出的最优值；用 Replay 校准，不在没有对比的情况下单独调高轮数/超时或靠 Prompt 口头要求“少查”。
- 事实附来源，建议列前提和推断，冲突保留未知；语义是否蕴含仍需人工抽查，不能用自动正则判分代替。

---

## 10. V2 分阶段实施计划

> 原则：**学习原理 → 源码审计 → 架构设计 → 集中修改 → 单元/集成测试 → 历史 Trace Replay → 全部完成后一次完整真实评测**。不对每个小改动单独跑真实模型评测。

### Phase 0：技术学习与基线冻结（不调用真实模型）

- 学习并记录：LangChain4j 工具调用/消息协议与 timeout/retry/maxTokens 配置；DashScope/Qwen 的 reasoning/thinking 参数与 `finish_reason` 行为（查官方文档 + 本地 mock 验证）；ReAct 循环、Tool Budget、Context Engineering、Evidence Ledger/缓存、评测设计。
- 冻结：EXP-001 六题问题、rubrics、数据/语料版本、现有源码与 Trace SHA；明确本报告中的 F/I/U 与未知项；记录实际工作树差异。
- 交付：设计文档/配置决策表（含 timeout、预算初值、错误分类）。
- 出口条件：每个 P0/P1 方案有明确接口与单测计划；无真实模型调用。

### Phase 1：离线验证基础设施（不调用真实模型）

- 在 `src/test` / `eval` 下建立 `ReplayHarness`：
  - 历史 Trace 回放器：以 `final_adopted.jsonl` 的 26 条记录 + 全部 34 条原始行为输入，回放历史工具结果/模型决策，验证新循环的确定性行为；D 读 `agentTrace.rounds`，C 由下一请求中累计 ToolExecutionResultMessage 数量差恢复批次（末批按 SKIPPED 处理），A/B 只测直答/证据注入/超时/截断分类；用规范化参数与原始结果对照，不能把旧调用结果配给新参数，分叉后标为未观测；
  - Mock LLM：按脚本返回 Tool Calls、最终文本、超时、`finishReason`、异常；
  - 指标收集：reason、请求数、工具调用（按状态）、上下文 bytes/token 估计、是否需要合成、最终答案空值、首个可答轮。
- 为现有行为补“特征测试”（characterization tests）：Recording 当前 `MAX_TOOL_ROUNDS`、RepeatGuard、Trace 字段；避免重构破坏协议。
- 出口条件：可在离线环境稳定复现 D01 C / D19 D / D29 D / D04 A 的关键路径；不需要网络/模型（工具结果可由历史 Trace 注入或用测试 fixture）。

### Phase 2：编排与控制面重构（P0-1、P0-2 的编排部分；集中修改）

- 实现 `AgentOrchestrator` 状态机、`BudgetPolicy`、`StopPolicy`、`EvidenceLedger`、`FinalSynthesisGate`、Trace v2；
- 将 `AgentService.chatWithTrace` 保持兼容签名（返回 `AgentTrace`/answer），内部改用新编排；`ChatController` 不变；保留原始请求走全文路径的兼容层；
- 移除“第 6 次请求后才判断”的路径；把 `MAX_TOOL_ROUNDS` 语义改清楚并配置化；
- 先使用 mock/脚本模型跑 Unit + Integration tests：
  - 第 N 轮仍有 Tool Call → 进入合成且工具数为 0；
  - 单轮 10 个调用 → per-round cap；
  - 连续空结果/重复 → 停止并合成；
  - 预算耗尽时（模型请求/工具/时间）行为确定；
  - 工具异常/超时 → 明确 stop reason，不吞错；
  - 旧 `AgentServiceTests`/`RepeatGuardTests`/`ToolRegistryTests` 全部适配通过。
- 交付：新循环、策略类、Trace v2、测试全部通过；暂不改工具 Schema/数据（用 mock 工具结果注入）。
- 出口条件：离线测试覆盖所有 P0-1/P0-2 路径；无真实模型调用。

### Phase 3：工具契约、实体解析与 Prompt v2（P0-4、P0-5）

- 工具层统一 `ToolResultEnvelope`，重构 `get_card`/`filter_cards`/`search_cards`/Archive/Strategy 的返回与提示；完成 `filter_cards.target` 映射、`get_card` NOT_FOUND hint、`search_cards` color 过滤/空结果提示、Archive 投影与缺失翻译标记、Strategy 元数据/阈值/score；
- Prompt 拆为版本化资源：base、fact、strategy、insufficient、final-synthesis；加入停止、预算、证据边界、回答结构、引用/未知标注条款；服务端检查截断/空文本/引用存在性；
- 更新/新增单测：工具契约（现有 `CardToolContractTests`、`ArchiveToolsOfflineTests`、`StrategyToolTests` 扩展）、Prompt 加载/版本快照、最终合成禁用工具的 integration test、缺数字/缺规则/截断夹具；
- 用 ReplayHarness 回放历史工具参数序列，验证契约变化后错误/空结果分类与预算行为。
- 出口条件：所有工具单测 + 离线 replay 通过；不调用真实模型。

### Phase 4：请求可靠性配置（P0-3）与可观测性（P1-8）

- 通过文档与本地 stub 验证 REASONING/thinking/timeout/maxTokens 行为；为 `LangChainClient` 增加可配置 timeout、maxRetries、maxOutputTokens、reasoning 参数（若 provider 支持）；
- 记录请求级 `finishReason`、reasoning/output tokens、attempt 次数与错误分类；超时/不可用按策略降级或重试（有限次）；启动预检数据/语料/缓存；分开记录预算拒绝与已发请求；
- 单测：用 JDK `HttpServer` 构造慢响应/截断响应/错误码响应，验证 timeout/retry/降级与 Trace；损坏夹具测试；
- 出口条件：慢响应测试稳定、重试次数可控、错误可观测；不产生真实模型费用。

### Phase 5：定向数据与知识库（P1-6；可与 Phase 3 并行，但需版本化）

- 接入 `mechanics.json`（扩展现有工具入口或轻量规则查询）；补 D01/D04 所需人工核验规则条目（带来源/版本/适用范围）；评分文本不得入库；
- 补 STS1 怪物 zh 招式翻译（至少 Reptomancer/Dagger），缺失字段显式标注；
- 对策略语料做离线检索评估（固定 dev/holdout 小集合，按中英文/直接问法/改写分层，保留未调参题），只补有证据的条目：Ironclad build、Act 2/3 精英对策、消耗/力量/格挡路线；每条含条件、反例、来源；
- 验证：离线 retrieval Hit@3/MRR/无相关文档比例 + 单元测试；不修改 EXP-001 原语料/归档（作为历史版本）；新增条目放新版本文件并在 header 记录版本哈希。
- 出口条件：D01/D04/D29 目标查询可检索到权威条目；D19/D29 离线召回达到预设门槛；无盲目爬取/大规模扩库。

### Phase 6：全量离线验证与回归

- 运行全部单元/集成测试 + 历史 Trace Replay + mock 终态测试；检查：
  - 无“请求后才判预算”、无无提示固定 ROUND_LIMIT；
  - 每轮/总调用上限、时间/token 预算、重复/空结果缓存生效；
  - 最终合成为工具禁用，输出非空且带证据引用/未知说明；截断不被判完整答案；
  - Trace v2 字段完整，评测 header 版本一致；计数守恒；
  - 离线 replay 覆盖 34 条行为，D41 不多一轮、D43 零工具仍能澄清。
- 修复所有离线发现的问题后再进入真实评测；**不在改造中途跑真实模型**。

### Phase 7：一次完整真实评测（EXP-002，仅在全部改造完成后）

- **模型/题集**：沿用 `qwen3.8-flash`、temperature 0.2、EXP-001 六题（D01/D04/D19/D29/D41/D43）作为回归基线；固定新 Prompt/Tool/Data/策略版本，记录 SHA；原题逐字保留，评分使用原 rubric；
- **请求配置**：统一 timeout（例如 120s 或经 Phase 4 验证的配置）、maxRetries、maxOutputTokens、reasoning/thinking 配置；全部写入 header；不要混用 60s 原始/120s 重试条件；
- **范围**：先跑 6 题 × V2 单次（预算允许且经授权时，可在同一批次交错运行冻结的 V1 D 与 V2，每题每版本重复采样以估算波动；预算不足优先六题各一条，并明确历史对照的时间偏差；重复不覆盖原记录）；
- **不重复对照组**：不再把它拆成每改一个组件就跑一次；EXP-001 的 D_CURRENT/原始记录作为历史基线；A/B/C 保留历史诊断用途；若需重跑 V1，作为系统差异单独记录；
- **指标**：每题 `reason`（ANSWER/BUDGET_SYNTHESIS/MODEL_ERROR）、模型请求数、工具调用数与状态分布、input/output/reasoning tokens、耗时、最终答案、内容状态（完整/部分/未知/失败）、人工 rubric 三点评分、证据支持/未知标注、是否出现无数据断言或补数；
- **验收（发布门槛）**：
  - 0 条 ROUND_LIMIT 零答案；超时有明确错误记录且不静默丢弃；
  - D41 保持单工具且时机数值正确；D43 零工具有效澄清；D19/D29 均交付有依据的可用建议（部分答案与完整正确分开计，未知不能替代应答项）；D01 不补空缺数字、D04 不编商店行为；
  - 无固定上限文案、截断冒充成功或调用配对错误；失败保留原行和原因，不挑最佳重试；
  - 按题检查质量后再比较成本（请求数/tokens/延迟）；与 EXP-001 对比时注意样本量限制（6 题探索性回归，不是统计显著性或线上正确率）。
- **失败处理**：若出现失败，只做根因记录；再次修改后需重新走离线验证，经批准再做一次针对性评测，不无限刷题。

---

## 11. 暂不实施的技术及原因

| 方向 | 是否建议现在做 | 理由（基于本次证据） |
|---|---|---|
| **增加更多工具** | **否（除机制/效果检索的定向扩展外）** | 已有 9 个工具覆盖卡牌/策略/5 类档案；D29 的失败主要是 `get_card` 误用、`filter_cards` 枚举、空结果恢复，不是缺工具；D01 的 Energy 关键词空是数据/规则缺失，新增工具也无法凭空产生商店实现/能量规则；增加工具会扩大路由空间与上下文 tokens，应先修统一契约。 |
| **引入多 Agent** | **否** | 当前单 Agent 的问题在“预算/停止/证据状态”，不是“职责多到必须拆分”；多 Agent 会增加调用次数、延迟、费用与调试复杂度；现有 Trace 显示流程短、工具执行快、失败集中在模型请求与循环控制，收益证据不足。 |
| **更换模型** | **否（作为第一步）** | 没有多模型横向对照、没有重复采样、请求参数未受控；D29 A/D04 A 的超时与大 reasoning 长度可能由配置/参数导致，不能在未核查 reasoning/timeout/maxTokens 前归因模型；先完成 P0/P1，若残余失败仍一致，再设计受控对比。 |
| **重建 RAG / 换向量库 / 加 reranker** | **否** | 策略检索已能返回部分相关片段；失败更多是语料覆盖（50 条短摘要、无 Reptomancer/build 指南）与缺少元数据过滤/阈值/查询规范化，而非向量基础设施；50 条全文扫描成本很低，先做离线检索评估 + 定向补数据/过滤，避免引入新存储/依赖；D19 的失败主因是循环不收敛/上下文而非“检索不到任何东西”。 |
| **复杂语义去重系统** | **否** | Trace 中没有 tool+arguments 完全相同的重复（RepeatGuard 目标），但有实体/语义级重复（且 D19 多为不同实体，精确缓存也无解）；通用 QueryKey 归一化 + 证据账本 + 预算足够解决这一问题；语义相似度/向量去重会引入延迟、跨字段误合并丢证据风险与额外复杂度，暂不值得。 |
| **盲目扩大知识库/自动爬取** | **否** | 当前问题不是“资料总量”，而是关键缺口（D04 商店规则、D01 能量规则、D29 怪物翻译/对策、D19 build 深度）；未验证的数据抓取会带来授权、版本、噪音与过拟合；应按缺口逐条补可溯源证据。 |
| **图数据库 / 知识图谱工程化** | **否** | 当前 50 条语料、937 张卡、181 遗物规模远未到图数据库收益点；核心缺失是数据建模与检索契约，不是图存储；加新依赖不符合当前学习/交付性价比。 |
| **微调 / RL / SpireNet 接入** | **否** | 样本量（6 题/26 条）、无稳定奖励与无可靠评测，微调/RL 无意义；SpireNet 是 STS2 策略概率，不能回答当前策略建议且无校准；先做可解释检索与编排。 |
| **多轮 Session 立即做** | **暂缓（P2）** | 不属于 EXP-001 六题；D45 等需要产品层设计（事实纠正/记忆范围）；先把单轮控制面做稳，再添加 Session，避免一次改动面过大。 |
| **数据库 Schema 重写 / 重新导入** | **否** | 当前卡牌/翻译/归档已能支持事实查询且 D41 证明可用；缺的是 schema 语义包装（target 枚举、效果检索）与少量数据补齐，不是底层表结构；重写会带来导入/索引/回归风险。 |
| **单独调高轮数/超时/靠 Prompt 要求“少查”** | **否（作为主要修复）** | 只提高轮数/超时会让 D19/D29 更久地消耗预算而不保证产生最终回答（当前第 6 次请求仍要工具），也解决不了 D04 的无依据外推；Prompt 口头要求不能保证预留最终回答或修复工具契约。 |

---

## 12. 尚不能确定的问题

1. **超时的直接物理原因**：是 provider 推理排队、网络、模型 thinking 长度，还是客户端配置（maxRetries/timeout）表达？**U**。已知超时请求与 reasoning/输出长度相关（D29 A 7850 reasoning、D19 B_FULL 5459 reasoning、D04 A 两次均超时），但缺少 provider 侧日志/请求参数证据。
2. **reasoning tokens 与 outputTokens 的精确口径**：44 个请求中 `output - reasoning` 最大 514，模式强烈暗示 reasoning 被计入 outputTokens 且不受 maxOutputTokens 约束；但**U** 是否所有 provider 版本一致，是否会因参数变化而改变计费/截断。需要 DashScope 文档或受控请求确认；当前不能认定配置失效。
3. **模型在完整合成后能否给出满足 rubric 的 D19/D29 答案**：C/D 均无最终答案，A/B 因超时/截断未能完整评估；**U**。需要 V2 修复后的最终合成输出才能判断模型综合能力。
4. **策略检索质量问题的原因比例**：语料覆盖、英文 query 对中文语料、embedding 召回、top-3 固定无阈值，各占多少？**U**。需要离线查询集 + 多种检索实验（如中文改写、元数据过滤、BM25/向量对比）才能归因；本轮未运行 Retrieval 实验。
5. **D04 的真实游戏行为细节（rubric 外）**：本报告采用 rubric 的评测侧实现证据（扣金前拦截/仍显示/提示）；**U** 其他版本补丁、STS2 行为是否一致；当前归档没有商店逻辑数据。
6. **模型能力是否是残余瓶颈**：需在 P0/P1 完成后做受控多模型/参数对比；当前**U**，不能宣布 Qwen 能力不足或足够。
7. **原始运行 `ARCHIVE_UNAVAILABLE` 的直接原因**：18 次实际调用失败与原始运行缺少 `SPIRE_DATA_DIR`/工作路径配置或文件结构问题高度一致（**I**），但原始 header 未记录 data-dir 值；**U** 具体是路径、文件还是格式。
8. **22 次 SKIPPED 工具请求的内容价值**：部分请求（D19 D R6 的 Red Skull/Brass、D29 D R6 的 get_card）从已有结果看可能低价值，但未执行无法完全判断；**U** 它们是否会显著改变答案。
9. **人工评分完整性**：`baseline-human-review-sheet.md` 与基线报告显示许多 rubric 点尚未人工回写；本轮六题的新答案（尤其 D01/D04/D19/D29 的 ANSWER/截断答案）没有全部完成正式人工评分；本报告中的答案判断基于工具证据与 rubric 对照，**不是完整双人盲评**。
10. **样本量对效果量的影响**：6 题、单次采样、多条件混杂导致无法估计改进幅度的置信区间；**U** 修复后的通过率提升幅度，只能作为探索性回归结果。线上题型分布、归档相对特定游戏构建的全量差异、中文别名覆盖也未知。
11. **模型为何改写用户实体**：D29 把“大头”改成史莱姆首领/守卫者、把 Reptomancer 写成第二层精英；是提示/检索驱动还是模型先验？**U**，需按请求内容复核/对照实验，不能直接归为“不认真读题”。
12. **D29 C 失败的独立贡献**：C_MINIMAL 用显示名调 get_card 与 Claude 风格分步有关，但同一 C 也缺少完整路由 Prompt；无法从单次观测分离 Prompt vs 模型行为。

---

## 13. 最终结论：如果我是技术负责人，最值得投入时间解决的三个问题

### 第 1：让检索收敛，并把已有证据转成答案（P0-1 + P0-2 的编排核心）

**为什么第一**：
- 5/26 最终采用记录直接以 `ROUND_LIMIT` 结束，且 D19/D29 这两道最需要综合的题全部失败；D19 D 在 31 次工具调用后、D29 D 在 R6 仍请求 6 个工具后没有给用户任何答案。D19 已有消耗联动证据，D29 已有匕首与群攻数据，缺的是“有机会在预算内综合并只回答有依据部分”。
- 这是**Java 编排层确定性缺陷**，不依赖模型随机性、不需要新模型/新数据；修复成本可控、可以用 mock 单测和历史 Trace Replay 完整验证，且能立刻把“工具调用多但无答案”变成“在预算内给出有边界的答案”。
- 它同时解决成本问题：当前第 6 次请求先花钱后判上限；V2 需要请求前预算、单轮/总调用上限、证据账本、无增量停止并预留一次无工具合成请求。

### 第 2：修工具契约与实体/枚举失真，让错误可识别、可恢复（P0-4，联动 P0-2）

**为什么第二**：
- D29 的主要可复现问题包括代际枚举泄漏（`AllEnemies` vs `AllEnemy`）、显示名当 ID（8 次）、空结果无恢复提示、跨职业候选（Watcher/Defect 牌）和问题改写失真；不先修契约，模型只能靠猜，Prompt 改法也无法可靠覆盖（C_MINIMAL 已证明去掉规则就退回错误行为）。
- `get_card`/`filter_cards`/`search_cards`/Archive/Strategy 的返回与错误统一，是低成本高收益的配套修复，也直接减少上下文和无效调用；但单独修不能解决 ROUND_LIMIT/超时，所以它需要与第 1 项的预算/证据账本一起交付。

### 第 3：让关键主张可核查，并处理截断/无依据外推（P0-5 + P0-3）

**为什么第三**：
- D04 只查两次就结束仍断言商店不卖药；D01 给缺数值的遗物补“每 3 次”、与 Coffee Dripper 自相矛盾；D19 A 被 `LENGTH` 截断仍记为 ANSWER——如果只降调用量/加快停止，可能只是更快地产生错答。必须把断言与证据绑定、把截断/未知/部分答案单独归类、把超时与输出/推理长度纳入统一请求配置与内容状态检查。
- 5/26 最终失败全部是 60s 超时；B8 即使放宽到 120s，D04 A 仍超时，D29 A 用 82.9s/7,850 reasoning tokens 才勉强返回且被 `LENGTH` 截断；88 个请求中 50 个输出超过 512、6 个 `finishReason=LENGTH`。如果不先解决超时/截断与请求参数可观测性，任何 V2 改造的真实评测都会被这些因素污染，无法判断优化是否有效。
- 处理方式包括先核对 provider 文档/配置（reasoning/thinking、timeout、maxRetries、max_tokens 语义，不一定换模型）、可配置 reasoning 预算、回答长度契约、对超时/截断的结构化降级与 Trace 记录、服务端检查空文本/引用/内容状态。

**紧随其后的第 4 项**：定向数据与知识缺口（D04 商店规则、D01 能量规则、D29 怪物中文/行为与 Reptomancer 对策、D19 策略语料深度）——它决定答案的“内容上限”，但当前 Trace 证明它**不是**超时、ROUND_LIMIT、上下文膨胀与工具误用的主因，因此按缺口逐条、可溯源地补，而不是扩大知识库。更长期再考虑受控模型对比和多轮 Session。

---

### 附：关键 Trace 与源码索引

| 主题 | 位置 |
|---|---|
| EXP-001 最终汇总 | `target/exp001/final-review-bundle/FINAL_REPORT.md`、`02_summary/final_adopted.jsonl`、`02_summary/experiment_matrix.csv` |
| 原始 9 份运行 | `target/exp001/final-review-bundle/01_raw/*/raw.jsonl` |
| 完整性/失败/污染记录 | `03_audit/integrity_check.json`、`failures_and_limits.json`、`contamination_records.json` |
| Agent Loop / Prompt | `src/main/java/com/spire/agent/agent/AgentService.java:24-130` |
| RepeatGuard | `src/main/java/com/spire/agent/service/RepeatGuard.java:22-86` |
| Trace | `src/main/java/com/spire/agent/service/AgentTrace.java:24-88` |
| ToolRegistry | `src/main/java/com/spire/agent/tool/ToolRegistry.java:13-63` |
| 卡牌工具 | `src/main/java/com/spire/agent/tool/CardSearchTool.java`、`CardDetailTool.java`、`CardFilterTool.java` |
| 档案工具 | `src/main/java/com/spire/agent/tool/ArchiveTools.java:22-108` |
| 策略工具 | `src/main/java/com/spire/agent/tool/StrategyTool.java:17-90` |
| 模型客户端 | `src/main/java/com/spire/agent/client/LangChainClient.java:21-42` |
| 数据/语料审计 | `docs/RETRIEVAL_CAPABILITY_AUDIT.md`、`docs/data/AGENT_DATA_GAP.md`、`<strategy>/README.md` |
| 评测协议/题集 | `eval/exp001/README.md`、`eval/dev-v1/questions.jsonl`、`eval/dev-v1/rubrics.jsonl` |

## 附录 A · 逐行回查索引

来源为 01_raw 下目录前缀和 raw.jsonl 物理行号，O 表示 exp001-rerun。采用列是 final_adopted.jsonl 行号。请求序列按轮列出结束原因和输入 token，T 为 TOOL_EXECUTION，S 为 STOP，L 为 LENGTH，X 为超时。工具列依次为执行、跳过、空结果、错误 JSON，后两项是执行子集。

|来源|采用|题与变体|业务终态|请求序列|工具|
|---|---:|---|---|---|---|
|B1#2|21|D41 C_MINIMAL|ANSWER|T2266 S2451|1 / 0 / 0 / 0|
|B1#3|22|D41 D_CURRENT|ANSWER|T2390 S2575|1 / 0 / 0 / 0|
|B2#2|19|D41 A|ANSWER|S80|0 / 0 / 0 / 0|
|B2#3|20|D41 B_FULL|ANSWER|S281|0 / 0 / 0 / 0|
|B2#4|23|D43 A|ANSWER|S71|0 / 0 / 0 / 0|
|B2#5|24|D43 B_FULL|ANSWER|S110|0 / 0 / 0 / 0|
|B3#2|25|D43 C_MINIMAL|ANSWER|S2257|0 / 0 / 0 / 0|
|B3#3|26|D43 D_CURRENT|ANSWER|S2381|0 / 0 / 0 / 0|
|B4#2|17|D29 C_MINIMAL|ROUND_LIMIT|T2271 T2934 T3525 T4124 T4888 T5770|22 / 4 / 10 / 0|
|B4#3|18|D29 D_CURRENT|ROUND_LIMIT|T2395 T3058 T3770 T4259 T4797 T5397|17 / 6 / 3 / 0|
|B5#2|4|D01 C_MINIMAL|ROUND_LIMIT|T2255 T2383 T2773 T3090 T3221 T3432|10 / 2 / 5 / 0|
|B5#3|5|D01 D_CURRENT|ANSWER|T2379 T2507 T3229 T3558 S3838|12 / 0 / 6 / 0|
|B6#2|8|D04 C_MINIMAL|ANSWER|T2259 T2627 S3373|4 / 0 / 1 / 0|
|B6#3|9|D04 D_CURRENT|ANSWER|T2383 S2739|2 / 0 / 0 / 0|
|B7#2|13|D19 D_CURRENT|ROUND_LIMIT|T2380 T2758 T4106 L5251 T6705 T7667|31 / 2 / 2 / 1|
|B8#2|—|D04 A|ERROR|X|0 / 0 / 0 / 0|
|B8#3|—|D19 B_FULL|ANSWER|L3090|0 / 0 / 0 / 0|
|B8#4|—|D29 A|ANSWER|L85|0 / 0 / 0 / 0|
|O#2|1|D01 A|ANSWER|S69|0 / 0 / 0 / 0|
|O#3|2|D01 B_FULL|ANSWER|S1567|0 / 0 / 0 / 0|
|O#4|3|D01 B_FIRST2|ANSWER|S561|0 / 0 / 0 / 0|
|O#5|—|D01 C_MINIMAL|ANSWER|T2255 T2654 T3346 T3699 T4043 S4280|18 / 0 / 6 / 4|
|O#6|—|D01 D_CURRENT|ANSWER|T2379 T2553 T2813 T3115 T3346 S3503|10 / 0 / 2 / 4|
|O#7|6|D04 A|ERROR|X|0 / 0 / 0 / 0|
|O#8|7|D04 B_FULL|ANSWER|S430|0 / 0 / 0 / 0|
|O#9|—|D04 C_MINIMAL|ANSWER|T2259 T2439 T2616 S3538|5 / 0 / 0 / 4|
|O#10|—|D04 D_CURRENT|ANSWER|T2383 T2563 S2742|4 / 0 / 0 / 4|
|O#11|10|D19 A|ANSWER|L70|0 / 0 / 0 / 0|
|O#12|11|D19 B_FULL|ERROR|X|0 / 0 / 0 / 0|
|O#13|12|D19 C_MINIMAL|ROUND_LIMIT|T2256 T2651 T4779 L6313 L8481 T10605|24 / 8 / 0 / 2|
|O#14|—|D19 D_CURRENT|ROUND_LIMIT|T2380 T2750 T3478 T4137 T4866 T4963|17 / 5 / 1 / 2|
|O#15|14|D29 A|ERROR|X|0 / 0 / 0 / 0|
|O#16|15|D29 B_FULL|ERROR|X|0 / 0 / 0 / 0|
|O#17|16|D29 B_FIRST2|ERROR|X|0 / 0 / 0 / 0|

## 附录 B · 全部动态工具批次

按原始请求顺序列出检索词或筛选主条件与返回条数、详情命中、策略 ID 或失败类型。省略 search_ 前缀。数字为候选数，分页写总量。完整参数、原文和语言见对应 calls[]，B 的静态材料见 evidence[]。

**B1#2 D41 C_MINIMAL**

- R1　relics(Anchor)→1

**B1#3 D41 D_CURRENT**

- R1　relics(Anchor)→1

**B4#2 D29 C_MINIMAL**

- R1　monsters(Reptomancer)→1，strategy→ic-014,ic-001,ic-020
- R2　monsters(Dagger)→1，strategy→ic-020,ic-014,ic-029
- R3　get_card(Whirlwind)→未找到，get_card(Cleave)→未找到，get_card(Body Slam)→未找到，get_card(Flame Barrier)→未找到，get_card(Feel No Pain)→未找到，get_card(Impervious)→未找到，get_card(Offering)→未找到，get_card(Spot Weakness)→未找到
- R4　cards(Whirlwind)→1，cards(Cleave)→1，cards(Body Slam)→1，cards(Flame Barrier)→1，cards(Feel No Pain)→1
- R5　get_card(IMPERVIOUS)→命中，get_card(OFFERING)→命中，get_card(SHOCKWAVE)→命中，get_card(PIERCING_WAIL)→未找到，get_card(IRON_WIND)→未找到
- R6　keywords(Explode)→跳过，keywords(Vulnerable)→跳过，cards(Piercing Wail)→跳过，cards(Battle Cry)→跳过

**B4#3 D29 D_CURRENT**

- R1　strategy→ic-008,ic-014,ic-007，monsters(Reptomancer)→1
- R2　monsters(Dagger)→1，filter_cards(AllEnemies)→总量0，strategy→ic-020,ic-014,ic-029
- R3　cards(旋风斩)→1，cards(碰撞)→1，cards(恶魔之火)→0，cards(铁斩波)→1
- R4　cards(横扫)→0，cards(全身撞击)→1，cards(Fiend Fire)→1，cards(放血)→1
- R5　cards(Cleave)→1，cards(Reinforced Body)→1，cards(Impatience)→1，cards(Feed)→1
- R6　get_card(FIEND_FIRE)→跳过，get_card(CLEAVE)→跳过，cards(Clash)→跳过，cards(Second Wind)→跳过，cards(Impervious)→跳过，cards(Burning Bridge)→跳过

**B5#2 D01 C_MINIMAL**

- R1　keywords(Energy)→0，keywords(Energy)→0
- R2　cards(Offering)→1，relics(Coffee Dripper)→1
- R3　cards(Brutality)→1，cards(Offering)→1
- R4　keywords(max)→0，relics(Footprint)→0
- R5　relics(Coffee)→0，potions(Energy)→1
- R6　cards(Bloodletting)→跳过，cards(Bloodletting)→跳过

**B5#3 D01 D_CURRENT**

- R1　keywords(Energy)→0，keywords(Energy)→0
- R2　relics(Nunchaku)→1，relics(Coffee Dripper)→1，cards(Bloodletting)→1，cards(Adrenaline)→1
- R3　relics(energy)→0，keywords(energy)→0，cards(Energy)→2
- R4　relics(Ice Cream)→1，keywords(Max)→0，cards(Max Energy)→0

**B6#2 D04 C_MINIMAL**

- R1　relics(Sozu)→1，relics(Sozu)→1
- R2　keywords(Potion)→0，potions(Potion)→5

**B6#3 D04 D_CURRENT**

- R1　relics(Sozu)→1，relics(Sozu)→1

**B7#2 D19 D_CURRENT**

- R1　strategy→ic-014,ic-008,ic-044
- R2　strategy→ic-014,ic-019,ic-021，strategy→ic-019,ic-007,ic-008，cards(Demon Form)→1，cards(Body Slam)→1，cards(Feel No Pain)→1，cards(Limit Break)→1
- R3　cards(Barricade)→1，cards(Fiend Fire)→1，cards(Corruption)→1，cards(Whirlwind)→1，cards(Howling Fist)→0，cards(Dark Embrace)→1，cards(Reckless Charge)→1，cards(Burning Pact)→1
- R4　cards(Twin Strike)→1，cards(Clothesline)→1，cards(Dropkick)→1，cards(Shockwave)→1，cards(Impervious)→1，cards(Feed)→1，cards(Battle Trance)→1，cards(Brutality)→1，cards(Spot Weakness)→1，cards(B)→INVALID_ARGUMENT
- R5　cards(Rupture)→1，cards(Bloodletting)→1，cards(Perfected Strike)→1，relics(Centennial Puzzle)→1，relics(Charon's Ashes)→1，relics(Brass Colossus)→0
- R6　relics(Red Skull)→跳过，relics(Brass)→跳过

**O#5 D01 C_MINIMAL**

- R1　keywords(Energy)→ARCHIVE_UNAVAILABLE，keywords(Energy)→ARCHIVE_UNAVAILABLE，cards(Bullet Time)→1，cards(Chemical X)→0
- R2　cards(Bloodletting)→1，cards(Adrenaline)→1，cards(Energy)→2，cards(Sanctity)→1
- R3　cards(Chemical X)→0，cards(Fragmented Sun)→0，relics(Coffee Dripper)→ARCHIVE_UNAVAILABLE，cards(Battery)→1
- R4　cards(Loop)→1，cards(Mega)→0，cards(Flux)→0，cards(Sanctuary)→0
- R5　keywords(Energy)→ARCHIVE_UNAVAILABLE，cards(Big Bang)→1

**O#6 D01 D_CURRENT**

- R1　keywords(Energy)→ARCHIVE_UNAVAILABLE，keywords(Energy)→ARCHIVE_UNAVAILABLE
- R2　relics(Coffee Dripper)→ARCHIVE_UNAVAILABLE，cards(Brutality)→1
- R3　cards(Adrenaline)→1，cards(Adrenaline)→1
- R4　cards(Bloodletting)→1，cards(Pandemonium)→0
- R5　relics(Nunchaku)→ARCHIVE_UNAVAILABLE，cards(Pandemonium)→0

**O#9 D04 C_MINIMAL**

- R1　relics(Sozu)→ARCHIVE_UNAVAILABLE，relics(Sozu)→ARCHIVE_UNAVAILABLE
- R2　potions(potion)→ARCHIVE_UNAVAILABLE，keywords(Sozu)→ARCHIVE_UNAVAILABLE
- R3　cards(Strike)→10

**O#10 D04 D_CURRENT**

- R1　relics(Sozu)→ARCHIVE_UNAVAILABLE，relics(Sozu)→ARCHIVE_UNAVAILABLE
- R2　relics(Sozu)→ARCHIVE_UNAVAILABLE，potions(potion)→ARCHIVE_UNAVAILABLE

**O#13 D19 C_MINIMAL**

- R1　strategy→ic-016,ic-002,ic-008
- R2　filter_cards(Power)→总量14，filter_cards(Skill)→总量25
- R3　filter_cards(Attack)→总量29
- R4　get_card(DEMON_FORM)→命中，get_card(BRUTALITY)→命中，get_card(FEEL_NO_PAIN)→命中，get_card(DARK_EMBRACE)→命中，get_card(CORRUPTION)→命中，get_card(LIMIT_BREAK)→命中，get_card(REAPER)→命中，get_card(SEVER_SOUL)→命中，get_card(PERFECTED_STRIKE)→命中，get_card→INVALID_ARGUMENT
- R5　get_card(BODY_SLAM)→命中，get_card(FEED)→命中，get_card(FIEND_FIRE)→命中，get_card(IMMOLATE)→命中，get_card(ARMAMENTS)→命中，get_card(RUPTURE)→命中，get_card(METALLICIZE)→命中，get_card(INFLAME)→命中，get_card(IRON_WAVE)→命中，get_card→INVALID_ARGUMENT
- R6　relics(Centennial Puzzle)→跳过，relics(Red Skull)→跳过，relics(Boxing Gloves)→跳过，relics(Runic Pyramid)→跳过，relics(Mark of Pain)→跳过，relics(Eternal Feather)→跳过，relics(Coffee Dripper)→跳过，relics(Cave Burner)→跳过

**O#14 D19 D_CURRENT**

- R1　strategy→ic-014,ic-029,ic-044
- R2　cards(Limit Break)→1，cards(Feel No Pain)→1，cards(Body Slam)→1，cards(Demon Form)→1，cards(Corruption)→1
- R3　cards(Whirlwind)→1，cards(Fiend Fire)→1，cards(Impervious)→1，cards(Inflame)→1，cards(Breakthrough)→0
- R4　cards(Brutality)→1，cards(Bludgeon)→1，cards(Offering)→1，cards(Clash)→1，relics(Centennial Puzzle)→ARCHIVE_UNAVAILABLE
- R5　relics(Coffee Dripper)→ARCHIVE_UNAVAILABLE
- R6　cards(Into the Breach)→跳过，cards(Reinforced Body)→跳过，cards(Shrug It Off)→跳过，cards(Battle Trance)→跳过，cards(Feint)→跳过
