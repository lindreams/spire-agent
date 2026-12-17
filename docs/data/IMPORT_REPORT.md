# Spire Agent 首次真实卡牌导入报告

本次在项目 Compose 的 PostgreSQL 17 上执行。导入前核对了 database/sql/V1__create_card_tables.sql 和 public 下两表的列、类型、主外键及唯一约束，结构一致，初始行数均为 0。未执行 DDL 或删除操作。

## 执行结果

| 游戏 | 首次卡牌 / en / zh | 第二次卡牌 / en / zh | 中文描述为 NULL | 英文 / 中文升级描述非空 |
|---|---|---|---:|---|
| STS1 | 360 / 360 / 359 | 360 / 360 / 359 | 0 | 359 / 91 |
| STS2 | 577 / 577 / 577 | 577 / 577 / 577 | 13 | 97 / 2 |
| 合计 | 937 / 937 / 936 | 937 / 937 / 936 | 13 | 456 / 93 |

两次提交后分别查询，均为 937 张卡牌、1,873 条翻译，孤立翻译 0 条。每代按 external_id 排序的内部 ID 序列摘要两次一致。每代内部重复 ID 为 0，跨代同名 ID 有 166 个，联合键将其分开。重复 UPSERT 可能消耗 identity 序列值，不影响已有主键。

第二次提交后独立读取数据库与四个源文件，逐条核对全部原始 JSON 对象、结构化字段、数组和两种语言的全部文本，差异为 0。另以数据库的空值安全比较核对 vars、upgrade、variants 与 raw_data 对应键，全部一致。JSONB 按内容比较，不要求原始键序或排版一致。

另用临时目录做失败测试，STS1 写入一条待提交的 ROLLBACK_PROBE 后，因缺少 STS2 文件触发异常。回查探针为 0 条，确认第一代写入也已回滚。

## 实现和字段映射

独立入口为 `src/main/java/com/spire/agent/importer/CardImporter.java`。pom.xml 引入 PostgreSQL JDBC 驱动，指定原 Spring Boot 主类。正常启动不会执行导入。Java 通过一个 JDBC 连接和一个事务读取两代文件，复用预编译语句，每代一次集合式 UPSERT。两代都成功才提交，异常回滚。

| 来源 | 目标及处理 |
|---|---|
| sts1、sts2 目录和 cards.json 的 id | game_code 取 STS1 或 STS2，id 写入 external_id。按两列联合键更新，数据库生成内部 id |
| type | card_type |
| rarity、color、target、cost、star_cost、image_url | 同名列，保留负费用和空值 |
| damage、block | STS1 读取顶层，STS2 读取 vars 同名键。无数值时为 SQL NULL，未解析描述 |
| tags、keywords | 按原顺序转为 PostgreSQL text[]，空数组保留 |
| vars、upgrade、variants、完整卡牌 | 前三项写入同名 JSONB，完整对象写入 raw_data。缺键为 SQL NULL，显式 JSON null 仍是 JSON null，空对象仍为 {} |
| cards.json | en 的 name、description、upgrade_description、description_template 分别取 name、description、upgrade.description、description_template。未读取 en.json |
| localization/zh.json 的 cards[原始 ID] | zh 的 name、description、upgrade_description 分别取 name、description、upgradeDescription，description_template 为 NULL |

卡牌 UPSERT 返回内部 id，翻译用 (card_id, locale) 更新。仅处理当前输入中匹配的记录，不清理历史行。普通数值列无法区分缺键与显式 null，卡牌可从 raw_data 区分。翻译表没有原始 JSON 列，缺失文本与显式 null 均保存为 SQL NULL。

## 源数据例外

- STS1 的 IMPULSE 无中文对象，仅写英文。中文文件有 423 个条目，其中 64 个 ID 未匹配卡牌，跳过这些条目。未创建占位卡牌。
- STS2 缺中文描述的 13 条均保留中文名称，描述为 NULL。涉及 ASCENDERS_BANE、CLUMSY、CURSE_OF_THE_BELL、DAZED、DEBRIS、FOLLY、GREED、INJURY、POOR_SLEEP、SOOT、SPORE_MIND、WOUND、WRITHE。
- STS2 有 36 个空 upgrade 对象，均保留。未补译或推算升级文本。

## 指定卡牌抽查

| 原始 ID | 中文名 | 游戏 | 伤害 / 格挡 | 核验结果 |
|---|---|---|---|---|
| SHRUG_IT_OFF | 耸肩无视 | 两代 | NULL / 8 | STS1 顶层与 STS2 vars 的格挡均正确 |
| DASH | 冲刺 | 两代 | 10 / 10 | 两项升级值在 STS1 是字符串 "+3"，在 STS2 是整数 3 |
| POMMEL_STRIKE | 剑柄打击 | 两代 | 9 / NULL | STS1 保留 magic_number 升级，STS2 保留 cards 升级 |
| NEUROSURGE | 精神过载 | STS2 | NULL / NULL | energy 升级值为 1，中英文升级描述均与源文一致。STS1 无此 ID |

## 重新执行

在项目根目录的 PowerShell 中运行。需要 JDK 21 或更高、Maven、运行中的 Compose PostgreSQL 和已建好的两张表。以下命令使用项目 Compose 解析后的凭据，不打印密码。

```powershell
$config = (docker compose config --format json | ConvertFrom-Json).services.postgres.environment
$env:POSTGRES_DB = $config.POSTGRES_DB
$env:POSTGRES_USER = $config.POSTGRES_USER
$env:POSTGRES_PASSWORD = $config.POSTGRES_PASSWORD
$env:SPIRE_DATA_DIR = 'D:\Projects\spire-archive\data'
$env:SPIRE_JDBC_URL = "jdbc:postgresql://localhost:5432/$env:POSTGRES_DB"
mvn -q compile org.codehaus.mojo:exec-maven-plugin:3.5.0:java "-Dexec.mainClass=com.spire.agent.importer.CardImporter"
```

也可直接提供 SPIRE_DATA_DIR、SPIRE_JDBC_URL、POSTGRES_USER、POSTGRES_PASSWORD 环境变量，执行最后一行。未设置 SPIRE_JDBC_URL 时使用 localhost 的 5432 端口和 POSTGRES_DB。各代 pending 行是事务内处理量，以最终出现 Card import committed. 为提交成功标志。
