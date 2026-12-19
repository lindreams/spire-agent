# Spire Agent 开发评测运行指南

> 公开版不分发开发题集。以下完整流程需在 eval/dev-v1/ 放置有权使用的 questions.jsonl、rubrics.jsonl 和兼容测试用 compat.json。无题集时请先运行[独立离线检查](../../README.md)。

本框架配合 本地 dev-v1 快照 使用。在仓库根目录运行。Java 21、项目 Maven 依赖、Python 3.10+，Python 只用标准库。默认不调用模型，不使用 LLM 裁判。

## 先验证离线链路

```powershell
python -B -X utf8 eval/dev-v1/verify.py
python -B -X utf8 -m unittest discover -s eval/runner -v
mvn -o "-Dtest=DevRunTests,DevLiveTests" "-Ddev.live=false" "-Ddev.exportMock=true" test
python -B -X utf8 eval/runner/dev.py plan --keys smoke
python -B -X utf8 eval/runner/dev.py plan
$mock = "target/dev-eval/offline-example"
python -B -X utf8 eval/runner/dev.py grade "$mock/raw.jsonl" --out "$mock/check-$(Get-Date -Format yyyyMMddHHmmss)"
```

Maven 的 -o 需要本地已有依赖。DevRunTests 让真实 AgentService 和 AgentTrace 使用模拟模型。上面的导出只覆盖固定的 offline-example/raw.jsonl，其内容均为模拟数据。DevLiveTests 会被跳过。模拟报告不能与真实报告配对，也不能当作能力分数。

## 当前可以测什么

|范围|处理方式|
|---|---|
|37 道普通单轮|走当前 Spring AgentService.chatWithTrace，逐题记录原始回答和每轮调用。|
|D31–D40、D45|当前每次调用都重建消息列表。这 11 题标记 UNSUPPORTED_HISTORY，零次模型请求。未来接入有真实历史的 DevRun.Adapter 后，声明 supportsHistory，每题 open 一次 Session，逐轮只送新消息。测试中的内存适配器只验证执行顺序与隔离。|
|D46、D49|同一模型客户端与 AgentService 实现，测试侧包装 ToolRegistry。仅匹配指定工具和参数才返回题设故障，D46 后续匹配返回模拟成功数据，D49 后续回到实际档案。重复请求可能被生产 RepeatGuard 复用，不跳过该限制。未触发标记 FIXTURE_NOT_TRIGGERED。单独报告这两题，不能用来估计真实故障发生率。|

问题与评分分进程处理。[DevRun](../../src/test/java/com/spire/agent/DevRun.java) 只读取 questions.jsonl。模型只接收原有系统消息、当轮用户文本和正常工具协议消息。题号、来源、组别、参考结论、人工记录不进入用户文本。故障模拟只通过工具结果返回预设数据。原有 EvaluationTests.Case 用于离线核对兼容投影，正式采集不读 compat.json 和验收集。不要把 eval 或运行报告目录设为检索语料。

## 第一轮真实采集建议

先选 D01、D04、D19、D27、D41、D42、D43、D47、D50、D45。依次覆盖基础机制、版本冲突、开放构筑、二代事件、两种工具、信息不足、无关请求、纯算术和记忆边界。预计 9 题实际发请求，1 题明确不支持。先检查工具注册、档案可读性、检索 ID、异常及用量字段，再安排 D46、D49 故障专项和其余单轮。小样本不外推到 50 题。

**以下采集命令会产生真实费用，本轮未执行。** 沿用应用的 DashScope 和数据库环境变量。示例使用本机档案路径。要测攻略检索，使用目标环境已有的 spire.strategy.corpus 和 spire.strategy.cache 配置，不要为评测临时更换语料。未配置 corpus 时没有 search_strategy，当前该工具只支持 STS1 IRONCLAD。检查 raw.jsonl 首行的 tools、strategyEnabled，不能把未注册工具归因于模型路由失败。

```powershell
$run = "smoke-$(Get-Date -Format yyyyMMddHHmmss)"
$revision = git rev-parse HEAD
$keys = "D01,D04,D19,D27,D41,D42,D43,D47,D50,D45"
mvn "-Dtest=DevLiveTests" "-Ddev.live=true" "-Ddev.run=$run" "-Ddev.revision=$revision" "-Ddev.profile=pc-local-v1" "-Ddev.keys=$keys" "-Dspire.archive=../spire-archive" test
$dir = "target/dev-eval/$run"
python -B -X utf8 eval/runner/dev.py grade "$dir/raw.jsonl" --out "$dir/initial"
```

dev.run 必须是新的字母、数字、下划线或短横线标识，dev.keys 必须显式指定唯一题号列表或 all。dev.profile 用于区分数据库快照、档案版本、服务区域、语料和缓存版本，不能写密钥。存在未提交代码时补充记录差异版本，单独的 Git HEAD 无法区分工作区。真实采集的 Maven 成功仅表示采集流程完成，应继续查看 ERROR、限轮和未测计数。每题落盘一次，中断后可以先对完整 JSON 行评分，尾部尚未执行的题为 NOT_RUN。如最后一行写入中断，保留原文件，在副本里去掉损坏的尾行再分析。换唯一运行名，仅对未测题重新采集。

## 评分与复核

[dev.py](dev.py) 在本地读取独立 rubrics.jsonl，输出 report.json 和 review.jsonl。原始轨迹、工具返回、问题和评审表均可能包含社区文字与本地资料，只供本地使用。target 可能被 Maven clean 清空，作为长期基线时把整个运行目录复制到受控的持久位置，保留当时的题库、评分和运行器版本。

1. 检查 report.json 中的 summary、byKind、byMode 和 scores。raw.jsonl 第一行包含配置和题库指纹，后续每题一行，traces 保留每轮模型用量、耗时、工具名字、原始参数、返回、状态和异常类型。异常时从 AgentService 的 INFO 日志恢复部分轨迹，日志不可用时标记 traceIncomplete。用量缺失保留 null，known 前缀只汇总可见部分，unknownUsage 按题计数。modelRequests 是逻辑模型调用，不含 SDK 内部重试。
2. metrics.calls 按轮次列出参数与结果 ID，支持策略 id、档案 source.id、卡牌 externalId、详情 card 和分页 items。documents 仅列 EXECUTED 的结果，保留顺序及重复，按调用查看工具与代际。返回候选不等同于答案引用。strategyCalls 不等同于已计费的向量调用次数。
3. [rules.py](rules.py) 对 22 道事实题及部分专项使用显式断言、计算和轨迹规则，每个评分点为 0、1 或 null。规则偏保守，未识别的文本、矛盾说法和开放题交人工。确定性规则只覆盖部分表达，首轮建议也复核自动项。NEEDS_REVIEW 不进入总分。无有效轨迹、未触发故障、未支持、待复核标准及运行失败分别呈现。points / possible 只针对三项已判定的任务，分母为零时没有成绩。报告时并列展示选择数、实际尝试、成功回答、已评分数和各失败原因，以免只看成功题。
4. 复制 initial/review.jsonl，逐行查看题面、回答、调用、三项标准及证据。只修改 points、reviewer 和 note，填整数 0 或 1，未定项留 null。修改自动分也需填写评审人和理由。多轮三项按轮次判断。保留 UTF-8 JSONL，每行一个对象。回填校验运行 ID、原始记录、评分标准和评分代码指纹，不接受跨运行套用。

```powershell
Copy-Item "$dir/initial/review.jsonl" "$dir/human.jsonl"
# 人工填写 human.jsonl 后执行
python -B -X utf8 eval/runner/dev.py grade "$dir/raw.jsonl" --review "$dir/human.jsonl" --out "$dir/final"
python -B -X utf8 eval/runner/dev.py compare "target/dev-eval/previous/final/report.json" "$dir/final/report.json"
```

评分目录必须新建。比较以后一份减前一份，只对双方完整评分的相同题号计算分差，单列增删、状态变化、耗时、Token、工具次数与文档变化。题面指纹不同拒绝比较，评分代码或标准变化需先按同版重新评分和复核。建议固定样本与配置，每次只变一个因素。单次延迟与输出有随机性。

## 费用估算

2026-12-19 核对[阿里云百炼 qwen3.8-flash 官方模型价格](https://help.aliyun.com/zh/model-studio/qwen3-8-flash)，按北京区普通输入每百万 Token ¥0.8、输出 ¥2.7 估算。plan 可用 --input-rate 与 --output-rate 修改费率。

|假设|每题模型请求数|每次输入 / 输出 Token|首轮 9 题|全部可执行 39 题|
|---|---:|---:|---:|---:|
|短回答|1|2,000 / 400|¥0.024|¥0.105|
|常规估算|2|3,500 / 700|¥0.084|¥0.366|
|长工具链|6|8,000 / 1,500|¥0.564|¥2.445|

以上是预算情景，没有使用历史模型实测值。每次输入含重复上下文、工具定义和返回内容。当前 Agent 最多执行 5 轮工具，可能发出第 6 次模型请求。长工具链估算不构成费用上限，未计向量服务、SDK 重试、缓存折扣、免费额度或额外推理用量。首轮按真实输入、输出和平台账单校准，再扩量。
