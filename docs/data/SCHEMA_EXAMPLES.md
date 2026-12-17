# Spire Agent 卡牌样本与 PostgreSQL 设计建议

本次只读检查 `D:\Projects\spire-archive` 下两代游戏的卡牌及中英文文件。统计覆盖全部卡牌，示例每代各取三张。下文路径均相对于该根目录。

## 数据来源与覆盖率

| 游戏 | cards.json 记录数 / 唯一 ID | zh.json 的 cards 条目 | 匹配卡牌 | 中文名称 / 描述 / 升级描述（匹配范围） | en.json 顶层键 |
|---|---:|---:|---:|---:|---|
| STS1 | 360 / 360 | 423 | 359 | 359 / 359 / 91 | mechanics |
| STS2 | 577 / 577 | 577 | 577 | 577 / 564 / 2 | monsters, mechanics |

两代中文都按 `cards[原始 ID]` 精确匹配。STS1 的 `IMPULSE` 无中文条目，另有 64 个中文 ID 未匹配卡牌。STS2 全部匹配，其中 13 条缺少描述，只有 `BORROWED_TIME` 和 `NEUROSURGE` 含升级描述。

两代 `data/{游戏}/localization/en.json` 均无 `cards`。下方英文名称、描述、升级描述和模板分别见卡牌原文的 `name`、`description`、`upgrade.description` 和 `description_template`。中文升级描述见 `upgradeDescription`。只展示源对象已有字段，保留字符串中的空格、换行和符号。

## STS1 样本

英文及完整卡牌来自 `data/sts1/cards.json`，中文来自 `data/sts1/localization/zh.json`。

### 普通（Common） · SHRUG_IT_OFF · 耸肩无视 / Shrug It Off

**完整卡牌 JSON（含英文）**

```json
{
  "id": "SHRUG_IT_OFF",
  "name": "Shrug It Off",
  "description": "Gain 8 Block.\nDraw 1 card.",
  "cost": 1,
  "type": "Skill",
  "rarity": "Common",
  "target": "Self",
  "color": "ironclad",
  "damage": null,
  "block": 8,
  "magic_number": null,
  "hit_count": null,
  "exhaust": false,
  "ethereal": false,
  "innate": false,
  "retain": false,
  "self_retain": false,
  "purge_on_use": false,
  "tags": [],
  "keywords": [],
  "upgrade": {
    "cost": null,
    "damage": null,
    "block": "+3",
    "magic_number": null,
    "description": "Gain 11 Block.\nDraw 1 card."
  }
}
```

**中文 · `cards.SHRUG_IT_OFF`**

```json
{
  "name": "耸肩无视",
  "description": "获得 8 点 格挡 。\n抽1张牌。"
}
```

### 伤害与格挡 · DASH · 冲刺 / Dash

**完整卡牌 JSON（含英文）**

```json
{
  "id": "DASH",
  "name": "Dash",
  "description": "Gain 10 Block.\nDeal 10 damage.",
  "cost": 2,
  "type": "Attack",
  "rarity": "Uncommon",
  "target": "Enemy",
  "color": "silent",
  "damage": 10,
  "block": 10,
  "magic_number": null,
  "hit_count": null,
  "exhaust": false,
  "ethereal": false,
  "innate": false,
  "retain": false,
  "self_retain": false,
  "purge_on_use": false,
  "tags": [],
  "keywords": [],
  "upgrade": {
    "cost": null,
    "damage": "+3",
    "block": "+3",
    "magic_number": null,
    "description": "Gain 13 Block.\nDeal 13 damage."
  }
}
```

**中文 · `cards.DASH`**

```json
{
  "name": "冲刺",
  "description": "获得 10 点 格挡 。\n造成 10 点伤害。"
}
```

### 多项变量与升级 · POMMEL_STRIKE · 剑柄打击 / Pommel Strike

**完整卡牌 JSON（含英文）**

```json
{
  "id": "POMMEL_STRIKE",
  "name": "Pommel Strike",
  "description": "Deal 9 damage.\nDraw 1 card.",
  "cost": 1,
  "type": "Attack",
  "rarity": "Common",
  "target": "Enemy",
  "color": "ironclad",
  "damage": 9,
  "block": null,
  "magic_number": 1,
  "hit_count": null,
  "exhaust": false,
  "ethereal": false,
  "innate": false,
  "retain": false,
  "self_retain": false,
  "purge_on_use": false,
  "tags": [
    "STRIKE"
  ],
  "keywords": [],
  "upgrade": {
    "cost": null,
    "damage": "+1",
    "block": null,
    "magic_number": "+1",
    "description": "Deal 10 damage.\nDraw 2 cards."
  }
}
```

**中文 · `cards.POMMEL_STRIKE`**

```json
{
  "name": "剑柄打击",
  "description": "造成 9 点伤害。\n抽 1 张牌。",
  "upgradeDescription": "造成 +1 点伤害。\n抽 +1 张牌。"
}
```

## STS2 样本

英文及完整卡牌来自 `data/sts2/cards.json`，中文来自 `data/sts2/localization/zh.json`。

### 普通（Common） · SHRUG_IT_OFF · 耸肩无视 / Shrug It Off

**完整卡牌 JSON（含英文）**

```json
{
  "id": "SHRUG_IT_OFF",
  "name": "Shrug It Off",
  "cost": 1,
  "type": "Skill",
  "rarity": "Common",
  "target": "Self",
  "color": "ironclad",
  "keywords": [],
  "tags": [],
  "vars": {
    "block": 8,
    "cards": 1
  },
  "upgrade": {
    "block": 3
  },
  "description": "Gain 8 Block.\nDraw 1 card.",
  "image_url": "/images/sts2/cards/shrug_it_off.png",
  "description_template": "Gain {block} Block.\nDraw {cards} card."
}
```

**中文 · `cards.SHRUG_IT_OFF`**

```json
{
  "description": "获得8点格挡。\n抽1张牌。",
  "name": "耸肩无视"
}
```

### 伤害与格挡 · DASH · 冲刺 / Dash

**完整卡牌 JSON（含英文）**

```json
{
  "id": "DASH",
  "name": "Dash",
  "cost": 2,
  "type": "Attack",
  "rarity": "Uncommon",
  "target": "AnyEnemy",
  "color": "silent",
  "keywords": [],
  "tags": [],
  "vars": {
    "damage": 10,
    "block": 10
  },
  "upgrade": {
    "damage": 3,
    "block": 3
  },
  "description": "Gain 10 Block.\nDeal 10 damage.",
  "image_url": "/images/sts2/cards/dash.png",
  "description_template": "Gain {block} Block.\nDeal {damage} damage."
}
```

**中文 · `cards.DASH`**

```json
{
  "description": "获得10点格挡。\n造成10点伤害。",
  "name": "冲刺"
}
```

### 多项变量与升级 · NEUROSURGE · 精神过载 / Neurosurge

**完整卡牌 JSON（含英文）**

```json
{
  "id": "NEUROSURGE",
  "name": "Neurosurge",
  "cost": 0,
  "type": "Power",
  "rarity": "Rare",
  "target": "Self",
  "color": "necrobinder",
  "keywords": [],
  "tags": [],
  "vars": {
    "cards": 2,
    "energy": 3,
    "power_neurosurge": 3
  },
  "upgrade": {
    "energy": 1,
    "description": "Gain [E][E][E][E].\nDraw 2 cards.\nAt the start of your turn, apply 3 Doom to yourself."
  },
  "description": "Gain [E][E][E].\nDraw 2 cards.\nAt the start of your turn, apply 3 Doom to yourself.",
  "image_url": "/images/sts2/cards/neurosurge.png"
}
```

**中文 · `cards.NEUROSURGE`**

```json
{
  "description": "获得[E][E][E]。\n抽2张牌。\n在你的回合开始时，给予自身3层灾厄。",
  "name": "精神过载",
  "upgradeDescription": "获得[E][E][E][E]。\n抽2张牌。\n在你的回合开始时，给予自身3层灾厄。"
}
```

## 两代结构对比

| 范围 | 顶层字段 | 实际分布 |
|---|---|---|
| 共有 | `id`, `name`, `description`, `cost`, `type`, `rarity`, `target`, `color`, `tags`, `keywords`, `upgrade` | 11 个键在两代每条记录中均存在 |
| STS1 独有 | `damage`, `block`, `magic_number`, `hit_count`, `exhaust`, `ethereal`, `innate`, `retain`, `self_retain`, `purge_on_use` | 360 条均有这些键，数值可为 null |
| STS2 独有且全部出现 | `vars`, `image_url` | 各 577 条 |
| STS2 独有且部分出现 | `description_template`, `star_cost`, `customizable`, `variants` | 分别为 319、21、1、1 条，后两项仅见于 MAD_SCIENCE |

- **相同字段的取值有差异。** DASH 的目标从 `Enemy` 变为 `AnyEnemy`。STS1 费用含 -2、-1，STS2 含 -1 和 30 个 null。仅凭这些文件无法确定每种特殊费用的玩法含义。
- **数值位置不同。** DASH 的伤害与格挡均为 10，STS1 放在顶层，STS2 放在 `vars`。SHRUG_IT_OFF 在 STS1 的 `magic_number` 为 null，STS2 明列 `vars.cards = 1`。不能将所有抽牌量统一从 magic_number 读取。
- **升级文本与数值需分开解释。** STS1 的 DASH 用字符串 `"+3"` 表示两项变化，英文升级描述写明两项均为 13。STS2 对应值是整数 3，未提供升级描述。STS1 的 POMMEL_STRIKE 中文升级文本写的是两处 `+1`，英文给出 10 和 2。两种文本都应照录。
- **动态键无法一律按同名匹配。** STS2 的 FIGHT_ME 有 `vars.power_strength` 和 `vars.enemy_strength`，升级却使用 `upgrade.strength`。仅按键名无法可靠判定作用对象。

## PostgreSQL 设计建议

以下表名和列名是建议。游戏标识和语言代码来自文件路径，均不写回原始对象。

| 存储位置 | 建议字段和类型 | 用途 |
|---|---|---|
| 卡牌主表 | `game`、`id` 用文本，组成联合主键 | 同一 ID 可跨代重复，保留大小写 |
| 主表普通列 | `type`、`rarity`、`target`、`color`、`image_url` 用文本，`cost`、`star_cost` 用可空整数 | 支持列表筛选，保留负值和空值，图片路径允许缺失 |
| 主表数值列 | 高频筛选的 `damage`、`block` 用可空整数 | 按代读取顶层或 vars 同名数值。只提取明确存在的整数，不从描述推算 |
| STS1 专有属性 | `magic_number`、`hit_count` 用可空整数，六个标志用可空布尔列 | 有检索需求时提取。STS2 缺键不能直接记为 false |
| 主表集合 | `tags`、`keywords` 可用文本数组 | 支持成员筛选，保留原始拼写 |
| 主表 JSONB | `vars`、`upgrade`、`variants` | 保留动态键、嵌套结构及不同值类型。低频的 customizable 可随原始对象保存 |
| 翻译表 | 以 `game`、`id`、`locale` 唯一标识，关联主表。名称、描述、升级描述、描述模板用文本 | 按语言检索，允许部分文本缺失 |

### 翻译与升级的导入规则

1. **独立存翻译。** 按文首路径提取中英文并记录来源。未匹配 ID 单独报告，不据此创建新卡。展示时可回退到英文，导入时不填补中文。
2. **完整保留 upgrade。** STS1 固定含 cost、damage、block、magic_number、description，费用为整数或 null，三项数值变化为字符串或 null。STS2 有 36 个空对象，97 个对象含 description，还出现 add_keywords、remove_keywords 数组。空对象、缺键、显式 null 分开保留，不能仅因没有升级描述就断定不能升级。
3. **查询值与原文分开。** 需要升级后数值时，按游戏和字段验证计算规则，再派生查询列。不要对全部数字统一做加法。英文升级文本可从原始 upgrade 提取至翻译表，由导入流程同步。
4. **按需保留原始对象。** 如需复查缺键与 null 的区别，可额外保存完整卡牌和本地化对象的 JSONB。JSONB 不保留原始排版和键序，逐字节复核仍以源文件为准。
