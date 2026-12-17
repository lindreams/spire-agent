# Spire Agent 卡牌检索能力审计

2026-12-17 · 本地 Compose 服务 postgres，PostgreSQL 17。通过 docker compose exec -T 在容器内运行 psql -X，设置 PGOPTIONS=-cdefault_transaction_read_only=on，SHOW transaction_read_only 返回 on。仅执行 SHOW 和 SELECT。范围为当前工作树和本地快照，未重跑导入。

**建议先增强名称消歧，新增按 ID 查详情和组合筛选两个工具。** 两代共 937 张卡，类型、稀有度、颜色、目标全部有值。效果检索先提供可解释的字面匹配，再逐个校验机制。暂缓卡牌向量化。当前最容易答错的是同名卡、特殊费用、升级数值和机制角色。

## 1. 从导入到 Agent

以下 Java 路径相对 `src/main/java/com/spire/agent/`。

- [建表 SQL](../database/sql/V1__create_card_tables.sql) 与 [导入报告](data/IMPORT_REPORT.md) 对应两张表。[架构文档](data/AGENT_DATA_ARCHITECTURE.md) 中的发布批次、别名、关系、证据和对局统计属于设计稿。[字段参考](data/DATA_SCHEMA_REFERENCE.md) 指出 STS1 精确版本未知，STS2 接近 0.107.1。game_code 只能区分代际，无法保证当前补丁适用。
- [CardImporter.IMPORT](../src/main/java/com/spire/agent/importer/CardImporter.java) 用 JDBC 集合写入。cards.id 为数据库生成的 bigint，目录决定 game_code，源 id → external_id，type → card_type。STS1 从顶层取 damage/block，STS2 从 vars 取。数组按元素导入，raw_data 保存整张英文源卡。翻译由英文源卡和 zh.json 按原 ID 匹配，英文升级文案取 upgrade.description，中文取 upgradeDescription，中文模板固定 NULL。
- [CardRepository.searchByName](../src/main/java/com/spire/agent/repository/CardRepository.java) 将 cards 的 game_code、external_id、card_type、rarity、color、cost、damage、block 和 card_translations 的 name、description、upgrade_description 映射到 [CardInfo](../src/main/java/com/spire/agent/model/CardInfo.java) 的 11 个同义驼峰字段。三项数值用可空 Integer。id/card_id 仅连接，locale 仅过滤。已入库但查询未读取的列为 target、star_cost、image_url、tags、keywords、vars、upgrade、variants、raw_data 和 description_template。
- [CardService](../src/main/java/com/spire/agent/service/CardService.java) 去首尾空白、校验非空并规范游戏和语言大小写。[CardController](../src/main/java/com/spire/agent/controller/CardController.java) 的 GET /api/cards/search 与 [CardSearchTool](../src/main/java/com/spire/agent/tool/CardSearchTool.java) 共用此方法。[AgentService](../src/main/java/com/spire/agent/agent/AgentService.java) 只注册并分派 search_cards。工具说明中的“关键词”容易误导模型。
- 实际 SQL 以 id = card_id 内连接，限定 game_code、locale，仅对 name 做 ILIKE '%输入%'，转义 !、% 和 _。lower(name) 完全相等优先，再按 name、external_id 排序，最多 10 条，无分页、跨语言回退或效果过滤。返回费用等字段不代表能按它们搜索。
- 实查 pg_indexes（public）共五个 B-tree。cards_pkey(id)、uq_cards_game_external(game_code, external_id)、idx_cards_filter(game_code, color, card_type, cost)、card_translations_pkey(card_id, locale)、idx_card_translations_name(locale, name)。前两表主键和联合唯一键支持详情连接；组合索引适合左侧列约束。名称索引可按语言缩小范围，普通 B-tree 难以加速前置通配符。无数组、JSONB、全文或向量专用索引。当前规模先测查询计划和耗时。

## 2. 实库字段分布

STS1 分母 360，STS2 分母 577。id、game_code、external_id 均 100% 非空。下表按 SQL 非 NULL 统计，取值后 × 为张数。image_url 有值分别为 0 和 577（100%，如 /images/sts2/cards/abrasive.png，未验证资源可访问性）。

|代际|列|非空张数（占比）|全部取值及频数|
|---|---|---:|---|
|STS1|block|50（13.9%）|0×1，2×2，3×3，4×4，5×11，6×6，7×6，8×4，9×1，10×3，11×2，12×3，13×1，15×1，30×2|
|STS1|card_type|360（100.0%）|Attack×118，Curse×14，Power×55，Skill×168，Status×5|
|STS1|color|360（100.0%）|colorless×44，curse×14，defect×76，ironclad×75，silent×75，watcher×76|
|STS1|cost|360（100.0%）|-2×20，-1×10，0×68，1×179，2×62，3×16，4×4，5×1|
|STS1|damage|118（32.8%）|0×3，2×1，3×10，4×9，5×9，6×12，7×17，8×11，9×7，10×8，11×2，12×8，13×2，14×3，15×4，16×1，18×1，20×3，21×1，24×2，26×1，30×1，32×1，50×1|
|STS1|rarity|360（100.0%）|Basic×15，Common×81，Curse×10，Rare×85，Special×8，Uncommon×161|
|STS1|star_cost|0（0.0%）|—|
|STS1|target|360（100.0%）|All×1，AllEnemy×25，Enemy×110，None×69，Self×154，SelfAndEnemy×1|
|STS2|block|71（12.3%）|2×1，3×3，4×4，5×14，6×8，7×8，8×8，9×4，10×3，11×6，12×3，13×3，15×2，16×1，30×2，50×1|
|STS2|card_type|577（100.0%）|Attack×195，Curse×18，Power×111，Quest×3，Skill×234，Status×16|
|STS2|color|577（100.0%）|colorless×64，curse×18，defect×88，event×27，ironclad×87，necrobinder×88，quest×3，regent×88，silent×88，status×12，token×14|
|STS2|cost|547（94.8%）|-1×10，0×105，1×293，2×94，3×41，4×2，5×1，9×1|
|STS2|damage|171（29.6%）|2×4，3×15，4×7，5×15，6×18，7×13，8×13，9×13，10×19，11×7，12×4，13×6，14×7，15×5，16×2，17×1，18×3，19×1，20×3，21×1，24×2，25×1，27×2，28×1，30×2，32×1，33×3，52×1，60×1|
|STS2|rarity|577（100.0%）|Ancient×18，Basic×19，Common×100，Curse×18，Event×19，Quest×3，Rare×155，Status×16，Token×10，Uncommon×219|
|STS2|star_cost|21（3.6%）|1×2，2×5，3×7，4×2，5×3，6×1，7×1|
|STS2|target|577（100.0%）|AllAllies×5，AllEnemies×35，AnyAlly×8，AnyEnemy×183，None×34，RandomEnemy×9，Self×303|

color 包含职业以外的牌池。跨代要分别映射 Enemy/AnyEnemy、AllEnemy/AllEnemies 等目标。STS2 有 30 张 cost 为 NULL，星费需单列展示。负数先保留原码，核验 X、不可打出等语义后再命名。固定费用范围排除负数和 NULL。damage/block 的零与缺值有别，不能据缺值断言无效果，也不能直接把基础伤害当作多段总伤害。

### 数组

四组数组 SQL 非空率均为 100%。频数按包含该值的不同卡计，一张可有多个值。

|代际|字段|空数组|有元素（占比）|元素及张数|
|---|---|---:|---:|---|
|STS1|tags|332|28（7.8%）|EMPTY×3，HEALING×8，STARTER_DEFEND×4，STARTER_STRIKE×4，STRIKE×13|
|STS1|keywords|360|0（0%）|无|
|STS2|tags|531|46（8.0%）|Defend×7，Minion×3，OstyAttack×13，Shiv×2，Strike×22|
|STS2|keywords|422|155（26.9%）|Eternal×7，Ethereal×18，Exhaust×98，Innate×9，Retain×11，Sly×8，Unplayable×26|

EMPTY 是真实标签。STRIKE 与 Strike 的拼写及适用范围应按代维护。

### JSONB

所有非 NULL 根值均为对象。完整键名、类型和频数见附录。缺键、JSON null、SQL NULL 和空对象分开统计。

|字段|STS1 非空 / 空对象|STS2 非空 / 空对象|实测内容和限制|
|---|---|---|---|
|vars|0（0%）/ 0|577（100%）/ 83|STS2 非空对象中的值全为数值。BASH 为 `{"damage":8,"power_vulnerable":2}`。cards、energy、repeat 等键须结合文案解释。|
|upgrade|360（100%）/ 0|577（100%）/ 36|STS1 BASH 的 damage 为字符串 "+2"，magic_number 为 "+1"，cost、block 为 JSON null，description 包含升级后 10 伤害、3 易伤。STS2 BASH 为 `{"damage":2,"vulnerable":1}`，与 vars 键名并非一一对应。另有增删关键词数组。禁止统一覆盖或直接相加。|
|variants|0（0%）/ 0|1（0.17%）/ 0|仅 MAD_SCIENCE。Attack、Power、Skill 各含 image、description 字符串及 riders 数组，各 3 项。Skill 基础文案 Gain 8 Block.，附加项如 Wisdom / Draw 3 cards.，字段为 name、description。|
|raw_data|360（100%）/ 0|577（100%）/ 0|STS1 ACCURACY 顶层 magic_number=4、exhaust=false。STS2 ABRASIVE 有 keywords=["Sly"]、vars.power_thorns=4、upgrade.thorns=2。两代均保存英文原文。|

## 3. 翻译与同名风险

合计 1,873 行，与导入报告总量一致。下表为去首尾空格后的有效文本数，比例以该代全部卡为分母。最后一列按 lower(name) 去重。

|代际|语言|行数 / 有名|描述|升级描述|模板|不同名称|
|---|---|---:|---:|---:|---:|---:|
|STS1|en|360 / 360|359（99.7%）|359（99.7%）|0|354|
|STS1|zh|359 / 359|359（99.7%）|91（25.3%）|0|353|
|STS2|en|577 / 577|564（97.7%）|97（16.8%）|319（55.3%）|569|
|STS2|zh|577 / 577|564（97.7%）|2（0.35%）|0|569|

STS1 IMPULSE 缺整行中文，英文描述为空串。STS2 同一批 13 张卡英文为空串、中文为 NULL，包括 DAZED、WOUND、INJURY。回退前要把空串视为缺失，两种语言都缺时明确返回未知。缺升级文案也不能推出无法升级。STS2 ABRASIVE 英文模板为 `Gain {power_dexterity} Dexterity.\nGain {power_thorns} Thorns.`，实际文案对应 1 和 4。模板只能部分辅助解释变量。

两代共享 166 个 external_id。英文 Strike 在 STS1 对应 4 张，在 STS2 对应 5 张。应保留代际、颜色与原 ID 供选择，不能默认第一条。

## 4. 检索能力判定

“直接实现”表示现表足够，当前线上调用路径仅有单语言名称搜索。以下命中数来自库内 SELECT，未做模型端到端测试。

|问题|判定|边界与证据|
|---|---|---|
|中文名、英文名|现有数据可以直接实现|已支持指定语言。双语候选可按 card_id 去重，匹配语言与输出语言分开。|
|玩家别名、黑话、旧称|需要增加新的数据源|需人工核验别名词表，保存代际、语言、候选 ID、来源，允许一对多。大小写归一只能解决拼写差异。|
|卡牌 ID 精确查询|现有数据可以直接实现|用 game_code + external_id，内部 id 仅供关联。|
|职业、费用、类型、稀有度|现有数据可以直接实现|按 color、cost、card_type、rarity 等值筛选。自然语言职业映射和特殊费用解释需要少量整理。|
|效果关键词|现有数据可以直接实现|按 description 字面查找，升级文本另选。英文 Exhaust 在两代名称均命中 0，描述分别命中 87、27。字面命中可包含对其他牌的操作。|
|多条件组合|现有数据可以直接实现|ironclad + 1 费 + Attack 实测分别 15、20 张，固定 LIMIT 10 会截断两组。|
|机制|需要少量数据整理|自身消耗可分别读取 STS1 raw_data.exhaust=true（78）和 STS2 keywords 含 Exhaust（98）。与上行文案匹配分开。复杂触发顺序、例外需要新增规则资料。|
|相似卡牌|需要少量数据整理|同代按费用、目标、类型、机制重合排序，展示相同点。若要求自由描述的功能近似，且规则召回不足，再引入语义检索或 RAG 做候选召回。|
|卡牌协同|需要增加新的数据源|同机制只能提示候选。需记录触发方、受益方、条件、反例、适用版本和证据。胜率结论还需要有分母的对局数据。|

## 5. 首批工具与路线

所有工具必传 gameCode、locale。列表按稳定顺序分页，返回 externalId、名称、color、命中依据及是否还有下一页。下列功能均无需改表。

|优先级 / 难度|工具与用户问题|其余参数|字段与行为|
|---|---|---|---|
|P0 低|收窄并增强 search_cards，“Strike 指哪张？”|keyword，可选 color、matchLocale、limit、offset|name、locale、card_id、game_code、external_id、color。明确只搜名称，完整匹配优先，同名列出候选。|
|P0 低|get_card，“这张牌的目标、星费和升级信息是什么？”|externalId|联合键查 cards，左连请求语言和英文翻译，返回 CardInfo 字段及 target、star_cost、keywords、tags，按需附 vars、upgrade、variants。标注回退语言与缺失项，保留未经解释的升级原值。|
|P0 中|filter_cards，“全部铁甲战士 1 费攻击牌有哪些？”|可选 color、cardType、rarity、target、costMin/Max、costCode、starCost、limit、offset|对应同名数据库列及翻译名称。范围与特殊码互斥，按卡分页，避免双语重复。|
|P1 中|扩展 filter_cards，“描述提到消耗”和“自身消耗”分别有哪些？|可选 effectText、textScope、mechanism，可与上述条件组合|description、upgrade_description 字面匹配沿用转义。机制走按代验证的 raw_data 布尔键或 keywords，返回命中字段。暂不单设重复搜索工具。|

1. **先交付 P0。** 用两代 BASH、同名 Strike、缺中文的 IMPULSE、两组 15/20 张组合结果验证代际隔离、消歧、回退与翻页。检查空值不被序列化成 0。
2. **再交付 P1。** 建立小型双语职业、目标、费用码及机制对照，区分自身属性、施加效果、触发收益。用消耗的两套统计做回归。优先核验升级差量及特殊费用，再根据真实未命中问题补别名。少量别名可先用版本化配置，规模扩大后再评估别名表。
3. **最后补知识。** 选取实问中 SQL 无法回答的问题，先整理可追溯规则与协同样例，再评估文档检索。

## 6. RAG 的必要性

**当前无需整表向量化。** 卡名、ID、精确费用、枚举、计数和组合过滤交给 SQL。字面包含、数组成员、JSON 键判断都属于确定性检索。向量无法补出缺失的中文升级文案或验证机制时序。

值得收集的内容包括分版本的机制定义、结算顺序与例外、补丁差异、带前提和反例的协同实测、注明角色与牌组环境的攻略。每段保留游戏、构建或快照、实体 ID、来源位置、日期、证据类别。规则与攻略观点分开。已确认的协同关系可结构化保存，文档用于解释原因。缺少样本与分母时不输出胜率。

先按代际和实体定位文档，用关键词检索建立基线。若同义改写、跨段规则问题经常漏召回，再比较混合召回与重排的命中率、引用正确率和跨版错误率。最终由 SQL 提供卡面事实，由检索文档提供有出处的机制解释。没有可靠来源时明确说明证据不足。

## 附录 A · 核心复核 SQL

以下为可独立运行的只读查询。数组元素按不同卡计，JSON 键频数按类型拆分。

```sql
SHOW transaction_read_only;
SELECT indexname, indexdef FROM pg_indexes WHERE schemaname='public';

select game_code,k,coalesce(sum(n) filter(where v is not null),0),round(100.0*coalesce(sum(n) filter(where v is not null),0)/sum(n),1),string_agg(v||'×'||n,', ' order by v)
FROM (select game_code,k,v,count(*) n
FROM cards
CROSS JOIN LATERAL (values ('card_type',card_type::text),('rarity',rarity::text),('color',color::text),('target',target::text),('cost',cost::text),('damage',damage::text),('block',block::text),('star_cost',star_cost::text)) a(k,v)
GROUP BY 1,2,3) s
GROUP BY 1,2 order by 1,2;
select game_code,count(*) filter(where cardinality(tags)=0),count(*) filter(where cardinality(keywords)=0),count(*) filter(where vars='{}'),count(*) filter(where upgrade='{}')
FROM cards
GROUP BY 1;
select game_code,k,string_agg(v||'×'||n,', ' order by v)
FROM (select game_code,k,v,count(distinct id)n
FROM cards
CROSS JOIN LATERAL(values ('tags',tags),('keywords',keywords)) a(k,arr)
CROSS JOIN LATERAL unnest(arr) u(v)
GROUP BY 1,2,3)s
GROUP BY 1,2;
select game_code,locale,count(*),count(nullif(trim(name),'')),count(nullif(trim(description),'')),count(nullif(trim(upgrade_description),'')),count(nullif(trim(description_template),'')),count(distinct lower(name))
FROM cards join card_translations on card_id=id
GROUP BY 1,2;

select game_code,k,typ,string_agg(key||'×'||n,', ' order by key)
FROM (select game_code,k,key,jsonb_typeof(value) typ,count(*) n
FROM cards
CROSS JOIN LATERAL(values ('vars',vars),('upgrade',upgrade),('raw_data',raw_data),('variants',variants)) a(k,j)
CROSS JOIN LATERAL jsonb_each(j)
GROUP BY 1,2,3,4)s
GROUP BY 1,2,3 order by 1,2,3;
select game_code,
       count(*) filter(where color='ironclad' and cost=1 and card_type='Attack'),
       count(*) filter(where 'Exhaust'=any(keywords)),
       count(*) filter(where raw_data->>'exhaust'='true'),
       count(*) filter(where t.description ilike '%Exhaust%'),
       count(*) filter(where t.name ilike '%Exhaust%'),string_agg(external_id,',') filter(where nullif(trim(t.description),'') is null)
FROM cards join card_translations t on id=t.card_id and locale='en'
GROUP BY 1;
select game_code,external_id,quote_nullable(t.description),quote_nullable(z.description),z.name
FROM cards join card_translations t on id=t.card_id and t.locale='en' left join card_translations z on id=z.card_id and z.locale='zh' where nullif(trim(t.description),'') is null or nullif(trim(z.description),'') is null;
select game_code,string_agg(external_id,',')
FROM cards join card_translations on id=card_id where locale='en' and name='Strike'
GROUP BY 1;
select count(*)
FROM cards a join cards b using(external_id) where a.game_code='STS1' and b.game_code='STS2';
select game_code,external_id,vars,upgrade
FROM cards where external_id='BASH';
select game_code,
       count(*) filter(where description is null),
       count(*) filter(where description=''),locale,
       count(description_template),
       count(upgrade_description)
FROM cards join card_translations on id=card_id
GROUP BY 1,4;
select key,jsonb_array_length(value->'riders'),jsonb_object_keys(value)
FROM cards cross join lateral jsonb_each(variants);
SELECT game_code, count(*), count(image_url), count(vars), count(upgrade),
       count(variants), count(raw_data)
FROM cards GROUP BY 1;
SELECT game_code, external_id, raw_data FROM cards
WHERE external_id IN ('ACCURACY','ABRASIVE','MAD_SCIENCE');
```

## 附录 B · JSONB 一级键全量清单

每项为键名 × 出现张数。null 表示显式 JSON null。未出现的键不计数。raw_data 内的 vars、upgrade、variants 另按对应列展开。

**STS1 · raw_data · array**

keywords×360, tags×360

**STS1 · raw_data · boolean**

ethereal×360, exhaust×360, innate×360, purge\_on\_use×360, retain×360, self\_retain×360

**STS1 · raw_data · null**

block×310, damage×242, hit\_count×347, magic\_number×183

**STS1 · raw_data · number**

block×50, cost×360, damage×118, hit\_count×13, magic\_number×177

**STS1 · raw_data · object**

upgrade×360

**STS1 · raw_data · string**

color×360, description×360, id×360, name×360, rarity×360, target×360, type×360

**STS1 · upgrade · null**

block×313, cost×318, damage×255, description×1, magic\_number×224

**STS1 · upgrade · number**

cost×42

**STS1 · upgrade · string**

block×47, damage×105, description×359, magic\_number×136

**STS2 · raw_data · array**

keywords×577, tags×577

**STS2 · raw_data · boolean**

customizable×1

**STS2 · raw_data · null**

cost×30

**STS2 · raw_data · number**

cost×547, star\_cost×21

**STS2 · raw_data · object**

upgrade×577, variants×1, vars×577

**STS2 · raw_data · string**

color×577, description×577, description\_template×319, id×577, image\_url×577, name×577, rarity×577, target×577, type×577

**STS2 · upgrade · array**

add\_keywords×27, remove\_keywords×22

**STS2 · upgrade · number**

accelerant×1, accuracy×1, attacks×1, black\_hole×1, block×68, block\_for\_stars×1, block\_next\_turn×1, block\_on\_exhaust×1, bomb\_damage×1, buffer×1, calcify×1, calculation\_base×10, calculation\_extra×1, cards×48, coolant×1, corrosive\_wave×1, cost×57, countdown×1, crimson\_mantle×1, cruelty×1, damage×155, damage\_back×1, danse\_macabre×1, debilitate×1, devour\_life×1, dexterity×4, doom×5, enemy\_strength\_loss×1, energy×23, envenom×1, extra\_block×1, extra\_damage×11, focus×3, forge×9, gold×2, hailstorm×1, heal×2, hp\_loss×1, increase×6, inferno×1, intangible×1, iteration×1, juggernaut×1, knockdown×1, lethality×1, loop×1, max\_hp×1, osty\_damage×10, outbreak×1, panache\_damage×1, parry×1, phantom\_blades×1, plating×3, play\_max×1, poison×5, poison\_per\_turn×1, power×6, prep\_time×1, repeat×10, replay×1, retain\_amount×1, rolling\_boulder×1, serpent\_form×1, shivs×1, sic\_em×1, skills×1, sleight\_of\_flesh×1, smokestack×1, sneaky×1, star\_next\_turn×1, stars×4, stars\_per\_turn×1, storm×1, strangle×1, strength×12, strength\_loss×6, summon×10, thorns×2, thunder×1, vigor×2, vulnerable×10, weak×6

**STS2 · upgrade · string**

description×97

**STS2 · variants · object**

Attack×1, Power×1, Skill×1

**STS2 · vars · number**

accelerant×1, attacks×1, block×71, block\_for\_stars×1, block\_next\_turn×1, block\_on\_exhaust×1, blur×1, bomb\_damage×1, calculation\_base×43, calculation\_extra×23, card\_play×1, cards×81, colossus×1, combats×1, corrosive\_wave×1, creative\_ai×1, curious\_reduction×1, damage×171, damage\_back×1, doom\_threshold×1, echo\_form×1, enemy\_strength×1, enemy\_strength\_loss×1, energized\_energy×1, energy×43, equilibrium×1, extra\_block×1, extra\_cost×1, extra\_damage×19, forge×10, frail×1, gold×4, heal×2, hp\_loss×10, increase×6, increment\_amount×1, loop×1, max\_hp×2, orb\_slots×1, osty\_damage×10, panache\_damage×1, play\_max×1, player\_strength\_loss×1, poison\_per\_turn×1, power×10, power\_accuracy×1, power\_afterimage×1, power\_arsenal×1, power\_biased\_cognition×1, power\_black\_hole×1, power\_buffer×1, power\_calcify×1, power\_consuming\_shadow×1, power\_coolant×1, power\_countdown×1, power\_crimson\_mantle×1, power\_cruelty×1, power\_danse\_macabre×1, power\_debilitate×1, power\_devour\_life×1, power\_dexterity×5, power\_disintegration×1, power\_doom×5, power\_envenom×1, power\_feral×1, power\_focus×5, power\_hailstorm×1, power\_inferno×1, power\_intangible×2, power\_iteration×1, power\_juggernaut×1, power\_knockdown×1, power\_lethality×1, power\_lightning\_rod×1, power\_mind\_rot×1, power\_neurosurge×1, power\_outbreak×1, power\_parry×1, power\_phantom\_blades×1, power\_plating×3, power\_poison×6, power\_prep\_time×1, power\_rolling\_boulder×1, power\_sentry\_mode×1, power\_serpent\_form×1, power\_sic\_em×1, power\_signal\_boost×1, power\_sleight\_of\_flesh×1, power\_sloth×1, power\_smokestack×1, power\_sneaky×1, power\_speedster×1, power\_spinner×1, power\_star\_next\_turn×1, power\_storm×1, power\_strangle×1, power\_strength×12, power\_sword\_sage×1, power\_thorns×2, power\_thunder×1, power\_vigor×2, power\_void\_form×1, power\_vulnerable×16, power\_waste\_away×1, power\_weak×14, power\_wraith\_form×1, put\_back×2, repeat×24, replay×1, retain\_amount×1, shivs×3, skills×1, stars\_per\_turn×1, stars\_var×11, strength\_loss×7, strength\_per\_vulnerable×1, summon×10, turns×3, violence\_hits×1, wisdom\_cards×1

