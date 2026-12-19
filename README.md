# Spire Agent

基于 Java、Spring Boot、LangChain4j 和 Qwen 的游戏知识助手。项目围绕双语工具查询、策略检索和多轮工具调用展开，重点研究如何用实验记录定位 Agent 的执行问题。

## 工程记录

1. [EXP-001 实验设计](eval/exp001/README.md)对照直接回答、固定证据与自主工具调用。
2. [V2 工程诊断](docs/V2_ENGINEERING_DIAGNOSIS.md)分析六道题、26 条采用记录和工具执行路径。16 条结束于 ANSWER，5 条触及轮数上限，5 条超时。终态不能替代正确性评分。
3. [V2 Agent Loop 技术方案与实施计划](docs/V2_AGENT_LOOP_DESIGN.md)定义请求预算、批次执行、调用配对、无工具合成及离线验收。这是下一阶段设计，当前生产循环尚未实施 V2。

## 可独立运行的离线检查

在仓库根目录使用 Python 3.10 或更高版本运行以下命令。它使用临时合成记录检查工具结果提取、历史快照匹配和模拟数据隔离，不请求模型。

~~~sh
python -B -m unittest discover -s eval/exp001 -p "test_*.py" -v
~~~

[评测框架](eval/runner/README.md)保留了开发集评分与对照流程。完整实验依赖本地授权题集、游戏归档、数据库和历史 Trace。公开仓库不包含玩家原帖、dev-v1 快照、人工评审表、原始模型请求、密钥或向量缓存。诊断中的本地路径仅用于标明证据来源。没有这些输入时，不能复现原始分数。请勿在公开 issue 中粘贴含密钥或个人信息的日志。
