# Spire Agent 数据架构建议

2026-12-17 · 设计稿，未创建数据库。首期使用 PostgreSQL 和离线导入，直接读 [文件索引](AGENT_DATA_INDEX.json)。Java 21 侧按来源、游戏和格式版本选解析器，查询层仅依赖经过审核的发布批次。

## 1. 四层及边界

|层|建议关系与关键字段|读写约束|
|---|---|---|
|原始|source(id, url, kind, access_terms, checked_at)、game_release(id, game, branch, version, build)、ingest_batch(id, source_id, release_id, fetched_at, parser_revision, status)、asset(batch_id, path, sha256, source_updated_at, raw_uri, payload_jsonb)|保留完整原字节和哈希，JSONB 用于检索。源发布时间、文件 mtime、采集时间分列。无权保留的外部内容只记链接与允许的摘要|
|标准化|entity(id, game, kind, source_key)、entity_revision(id, entity_id, release_id, batch_id, extra_jsonb)、entity_text(revision_id, locale, name, description, template, fallback_from)|同一实体可有多个候选修订。publication(id, release_id, status) 与 publication_item(publication_id, entity_id, revision_id) 唯一选定展示版本，避免逐字段混版|
|扩展知识|mechanism、archetype、knowledge_node、relation(subject_id, predicate, object_id, release_id, condition_jsonb, polarity, review_status)、evidence(relation_id, asset_id, pointer, author, evidence_type, checked_at)|节点外键指向实体、机制或流派。结论可对应多条证据，区分规则、推断、观点、统计。反例及冲突独立存储|
|统计|run(id, release_id, mode, ascension, outcome, abandoned)、seat(run_id, seat_no, character_id)、decision(id, seat_id, floor, kind, ordinal)、offer(decision_id, slot, entity_id, picked)、inventory_change、metric(cohort_id, definition_id, subject_id, numerator, denominator, lower_ci, upper_ci, computed_at)|局、席位、决策、候选分开。定义版本、样本来源及排除条件随 cohort 保存，保留分子分母，缺分母不出比率|

### 实体细化

- card_revision 设 color、type、rarity、cost_kind、cost、base_damage、base_block、target。费用区分固定、X、不可打出和未知。card_upgrade 按等级保存差量、最终值及验证状态。relic_revision 存 tier，potion_revision 存 target 和 duration_kind。trigger_effect 存触发时点、主体、作用对象、数量、持续期和条件。未识别时保留原文。
- character_revision 配 starting_card(quantity)、starting_relic。monster_hp 按进阶范围拆上下限，monster_move 与 transition 保存招式及转移条件。event_page、event_choice、choice_effect 保存顺序、代价和结果。嵌套公式和少见条件先留 JSONB，稳定且频繁过滤的字段再提升为列。
- entity 唯一约束 (game, kind, source_key)，source_key 是内部选定的规范键。source_alias(source_id, release_id, kind, external_id, entity_id) 处理名称、旧 ID 和异源格式。禁止只按同名合并。外键或复合约束保证实体、发布、关系属于同一代。
- B-tree 覆盖来源别名、发布与实体、语言名称、职业费用、关系正反向、版本进阶及决策席位。只给实际存在的 JSON 路径查询加表达式索引或 GIN。完整文件保留在受控存储，JSONB 不保留原始空白和键顺序。原始战绩隔离、脱敏，禁止将账户或种子直接送入 RAG。

## 2. 更新、冲突和回滚

1. 固定游戏、分支、构建、解析器哈希和输入清单。同输入同解析器重复执行应幂等。原库版本未知时使用独立快照标识，不能按文件日期认定版本。
2. 先入暂存区，核验哈希、形状、ID、引用、语言、占位符和版本增删。缺字段与明确零值分开。候选缺失项标记待审，禁止级联删除旧版。用 BORROWED_TIME 升级和 SCARE 消失作回归样例。
3. field_claim(revision_id, field_path, typed_value_jsonb, asset_id, json_pointer, method, review_state) 记录冲突证据。机制优先同版实测和逻辑，文案优先同版本地化，补丁说明用作变更线索。社区推断不得覆盖基础事实。冲突未解则返回未知。
4. 发布前核实关键实体、外键和语言回退，按分支事务切换 publication 指针。回滚只切指针。变更实体关联的知识边、搜索片段和指标标记待重算，未变内容仍需验证适用版本。

## 3. 关系和检索

先建实体到机制的有向边，如自身获得力量、削弱敌方力量、按力量放大。再用条件匹配生成卡卡、遗遗、卡遗候选，区分协同、冲突和无证据。流派成员标注核心、支撑、替代、代价及适用阶段。多组件条件用 rule 与 rule_member 表达，不把三件套强拆为两两成立。用已审核的机制路径解释结论。

SQL 先限定游戏、分支、版本、职业和审核状态。RAG 仅检索同范围的规则解释、事件页、Boss 阶段、带出处攻略及补丁，片段携带来源、修订和语言。数值计算走 SQL 或确定性规则。无向量检索也可先跑基础查询。

## 4. 指标契约

- 选取率按包含该卡的有效奖励决策计，分子为其中选择该卡的次数。一次展示多份同卡只计一次。跳过保留在分母，商店、强制获得、变牌分开。无法重建奖励边界时只能报告候选行口径。
- 获得后胜率以曾获得该实体的合格席位为分母，最终持有胜率另算。遗物曝光率需要完整可见的展示机会，只有获得记录时仅报获得率。分支、职业、进阶、单多人、胜利终点、弃局处理需显式声明。
- 组合和流派固定观察楼层，限制到达该楼层的可比玩家，使用当时库存，禁止用终局牌组预测早期决策。比较单件、双件、均无四组，控制版本、楼层、血量、玩家水平和选择偏差。报告样本量与区间，重复玩家或多人局按聚类处理。小样本不排名，阈值由验证集与精度目标决定。相关性不能证明选牌导致胜利。
