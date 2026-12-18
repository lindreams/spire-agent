# 查询、调用轨迹与评测

## 本地运行

沿用项目的 Java 21、Maven、PostgreSQL 卡牌库及 DASHSCOPE_API_KEY、DASHSCOPE_BASE_URL、DASHSCOPE_MODEL 配置。PowerShell 示例：

```powershell
$env:SPIRE_DATA_DIR = 'D:/Projects/spire-archive/data'
mvn spring-boot:run
```

ArchiveTools 优先读取 spire.data-dir，其次 SPIRE_DATA_DIR，再其次是 spire.archive 指向的仓库下的 data，默认 ../spire-archive/data。测试时避免同时设置不同路径。文件按需加载并缓存，更新档案后重启。缺文件时返回 ARCHIVE_UNAVAILABLE，不影响卡牌工具启动。

ToolRegistry 新增 search_relics、search_potions、search_monsters、search_events、search_keywords。统一参数示例：

```json
{"gameCode":"STS2","locale":"zh","keyword":"赤牛"}
```

gameCode 取 STS1 或 STS2，locale 取 zh 或 en。支持双语名称片段、别名和完整 ID，忽略大小写。精确名和 ID 优先，同级优先指定语言，最多五条。无命中为 []，非法参数为 INVALID_ARGUMENT。source 保留原始属性和选项，zh 为中文补充，缺失时为 null。matchedLocale 为 en、zh 或 id，exactName 只表示名称命中。普通与进阶血量按各代原结构读取，勿将中文招式列表按位置强行配对。

## 排查一次请求

GET /api/chat/langchain?message=... 仍返回原有 question 和 answer。/api/chat 是独立客户端，不经过 Agent。AgentService.chatWithTrace 返回 AgentTrace，chat 仍返回字符串。INFO 日志中搜索 agent_trace 和 requestId，每次一条 JSON，索引 rounds 即顺序，长度为模型调用次数。每轮含模型文本、finishReason、modelMs、输入输出和总 Token，以及按顺序排列的 calls（ID、名称、参数、返回值、耗时）。

toolCalls 统计进入注册表的尝试次数。EXECUTED 包括正常返回的结构化错误，FAILED 表示抛异常，REUSED 和 SKIPPED 不计入。reason 为 ANSWER、ROUND_LIMIT、REPEAT_LIMIT 或 ERROR，异常仍向上抛。缺少任一轮用量时 totalTokens 为 null。计时单位为毫秒，startedAt 为 Unix 毫秒时间戳。统计边界是 Agent 调用，不含 HTTP、日志写入及 SDK 内部重试细节。

**日志和评测报告含完整问答及工具数据**，请限制访问和留存，分享前脱敏。持久化使用 Spring Boot 的 logging.file.name 指向受控文件。

## 验收与回归

```powershell
# 全量编译、数据库与档案测试，不发模型请求
mvn "-Dspire.archive=D:/Projects/spire-archive" package

# 显式启用真实模型，消耗 API 额度
mvn "-Dspire.archive=D:/Projects/spire-archive" "-Dtest=EvaluationTests" "-Deval.live=true" "-Deval.out=target/base.json" test
mvn "-Dspire.archive=D:/Projects/spire-archive" "-Dtest=EvaluationTests" "-Deval.live=true" "-Deval.baseline=target/base.json" "-Deval.out=target/current.json" test
```

src/test/resources/eval.json 每类每代各一题。可用 -Deval.cases=路径 替换。key 必须唯一，改变题意时换 key。离线 verifyArchive 用两种 locale 各执行一次，检查首条 ID、名称精确命中、翻译和事实。在线 benchmark 串行调用 Agent，按实际执行的工具、版本和结果中目标 ID 验证检索，按正常结束且答案命中所有 checks 正则验证事实。规则匹配不能识别所有否定、矛盾或同义改写，需结合 trace 复核。当前评分器针对五类档案工具的返回结构。

默认报告 target/eval.json。summary 含通过数、工具与答案分别通过数、平均和 P95 用时、总调用数、已知 Token 合计和用量未知题数。异常题计失败并继续，异常详情见日志，异常题调用数未纳入报告合计。对比时查看 previousSummary 和 changes（FIXED、REGRESSION、NEW、REMOVED）。任一题失败会先写报告再令测试失败。target 会被 clean 清空，需长期保留的基线请另存。
