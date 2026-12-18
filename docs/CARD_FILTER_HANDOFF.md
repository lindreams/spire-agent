# 组合筛选与遗物数据交接

本轮只提供查询后端，未注册模型工具、修改 Agent 循环、增加对外接口或执行数据库迁移。依赖原有 V1 两张表，沿用当前导入快照。

## 下一步只需接工具

在 `CardFilterTool` 中调用 `cardService.filterCards(gameCode, locale, filter)`。先用下例验证 Service，再设计自己的工具描述和 Schema。

```java
var filter = new CardFilter("ironclad", "Attack", null, null,
        1, 1, null, null, 10, 0);
CardPage first = cardService.filterCards("STS1", "zh", filter);
```

| 输入 | 约定 |
|---|---|
| gameCode，locale | 必填。STS1 或 STS2，zh 或 en。缺整行中文时返回英文名，并在每张卡标明 resolvedLocale |
| color，cardType，rarity，target | 依次为牌池、类型、稀有度、目标，大小写不敏感。使用原库枚举。STS1 的 Enemy 和 STS2 的 AnyEnemy 分开传 |
| costMin，costMax | 闭区间。固定 1 费就传 1、1。只传上界也会排除负码和未知费用 |
| costCode，starCost | 原始特殊费用码仅允许 -1、-2，与固定费用范围互斥。星费单独等值匹配 |
| limit，offset | 页大小默认 10，范围 1–50。偏移从 0 开始。可选字段未提供时传 null，尤其别把缺失数值转为 0 |

`CardPage` 含 gameCode、requestedLocale、total、limit、offset、hasMore、items。结果按同代 externalId 稳定排序。下一页沿用筛选条件，把 offset 增加本页 items 数。用户问数量时读 total，问完整列表时检查 hasMore。每张卡仅返回候选字段，详情交给已有的 get_card。参数异常 `CardService.InvalidCardArgument` 可转成工具错误，数据库异常应保留失败语义。此方法不做自然语言到枚举的转换。

## 核对用例

| 输入 | 预期 |
|---|---|
| 铁甲战士 1 费攻击牌，页大小 10 | STS1 共 15 张，分 10 + 5。STS2 共 20 张，分 10 + 10。offset=20 均应为空，total 保留 |
| STS1 上述组合加 Common、Enemy | 6 张。可与 CardFilterDatabaseTests 中的 ID 集合对照 |
| 仅 costMax=0 | STS1 为 68，STS2 为 105 |
| 仅 starCost=1 | STS2 为 CLOAK_OF_STARS、CRESCENT_SPEAR |
| STS1、zh、defect、Skill、Uncommon、1 费 | IMPULSE 仍有一行，resolvedLocale=en |
| costCode=-1 与 costMin=1 同传 | 参数错误，不能返回空列表冒充无结果 |

2026-12-18 在副本用 JDK 25、Java 21 编译目标和本机 Maven 缓存验证。CardFilterTests 6 项、RepeatGuardTests 8 项、CardToolContractTests 6 项、ArchiveProbeTests 1 项通过。额外将 Java 生成的 SQL 与参数在 SQLite 内存表运行，用原始 JSON 独立计算预期，164 组查询、4,158 行输出（含重复）一致。这个临时交叉检查不覆盖 PostgreSQL 方言、JDBC 驱动和真实模型调用。

本机 PostgreSQL 可用且已导入原始卡池时，从项目根目录运行下列命令，选中 6 项单测和 4 项 PostgreSQL 测试。后 4 项在上述副本中只编译，尚未连接实库执行。

```powershell
mvn "-Dtest=CardFilterTests,CardFilterDatabaseTests" test
```

## 遗物与机制盘点

数据源为本地 Spire Archive 的 data/{sts1,sts2} 下 relics.json、localization/zh.json、cards.json、keywords.json、card_powers.json。只读核对。未把未匹配的本地化条目视作可用遗物。

| 核对项 | STS1 | STS2 |
|---|---:|---:|
| 遗物条目 / 唯一 ID | 181 / 181 | 296 / 296 |
| 有中文名称及描述的遗物 | 181 | 296 |
| 额外中文条目 | 14 | 0 |
| color 非空 / counter 非空 | 11 / 28 | 296 / 0 |
| keywords 条目 / card_powers 键数 | 48 / 66 | 7 / 239 |

两代共享 75 个遗物 ID。SHURIKEN 在 STS1 为 Uncommon，counter 为 0，在 STS2 为 Rare，未带 counter。按 gameCode + externalId 识别，保留源字段，不能把缺失值补成 0。后续遗物导入从英文条目出发，按 ID 关联中文，跨代不能合并。现阶段保留独立来源快照，换补丁后再验收。

**力量机制最小样例。** STS1 下面 5 张卡都存在，却都不在 card_powers 的键中。只看这份映射会漏掉整个样例。下表按基础文案归纳，供工具和策略实验使用，不表示选牌强度。

| STS1 实体 | 角色 | 条件或反例 |
|---|---|---|
| INFLAME | 获得力量 | 基础文案为获得 2 点力量 |
| FLEX | 临时获得 | 回合结束失去相应力量 |
| SPOT_WEAKNESS | 条件获得 | 敌人意图攻击时才触发 |
| LIMIT_BREAK | 倍增 | 依赖已有力量，不能当作无条件启动手段 |
| HEAVY_BLADE | 受益 | 放大力量对本牌伤害的影响，不提供力量 |
| VAJRA | 战斗开始触发 | 开战获得 1 点力量 |
| SHURIKEN | 回合内按打出次数触发 | 每打出 3 张攻击牌获得 1 点力量。一张 TWIN_STRIKE 打两次仍只算打出一张 |
