# Spire Agent 原始 JSON 字段参考

2026-12-17 · 采用 Archive 原库。STS1 精确版本未知，本机游戏 build 10180494 不能证明原库版本。STS2 接近 0.107.1（2026-06-18），BORROWED_TIME 的 upgrade 与历史快照有差异。未混入 0.115.0 测试候选或历史目录。

## 正式导入路径

8 个主文件均为 UTF-8 JSON 数组，名称和描述主要为英文。语言包按类别 → 原样 ID → 文案读取，例如 zh.json 中的 cards.BASH.name。只需英文主表时可省略语言包。已核对以下 12 个文件与 [原始索引](AGENT_DATA_INDEX.json) 的 SHA-256。索引内相对路径以 D:/Projects/spire-archive 为根，日期为文件修改时间。

|文件绝对路径|用途或条数|修改日期|
|---|---|---|
|`D:\Projects\spire-archive\data\sts1\cards.json`|360 条|2026-08-30|
|`D:\Projects\spire-archive\data\sts1\relics.json`|181 条|2026-08-30|
|`D:\Projects\spire-archive\data\sts1\potions.json`|42 条|2026-08-30|
|`D:\Projects\spire-archive\data\sts1\events.json`|52 条|2026-08-30|
|`D:\Projects\spire-archive\data\sts1\localization\zh.json`|语言覆盖|2026-08-30|
|`D:\Projects\spire-archive\data\sts1\localization\en.json`|语言覆盖|2026-08-30|
|`D:\Projects\spire-archive\data\sts2\cards.json`|577 条|2026-09-01|
|`D:\Projects\spire-archive\data\sts2\relics.json`|296 条|2026-08-30|
|`D:\Projects\spire-archive\data\sts2\potions.json`|63 条|2026-08-30|
|`D:\Projects\spire-archive\data\sts2\events.json`|66 条|2026-08-30|
|`D:\Projects\spire-archive\data\sts2\localization\zh.json`|语言覆盖|2026-09-07|
|`D:\Projects\spire-archive\data\sts2\localization\en.json`|语言覆盖|2026-08-30|

## 读取约定

统计基于全量主表。类型为实际观测值，未出现 null 不保证未来必填。缺键按直接父对象计数，数组元素行按全部元素计数。空串、空数组和空对象另列，0 和 false 均为有效值。动态对象键只展示当前集合。

- id 为区分大小写的字符串，八个文件内各自唯一。按游戏、版本、类别、原样 ID 定位。例如两代攻击药水分别为 ATTACKPOTION 和 ATTACK_POTION。
- 卡牌 color 表示所属池。cost 保留原始整数或 null，负值保留原样。STS1 的 upgrade 含字符串增量及完整说明。STS2 的 vars、upgrade 采用动态键，description_template 需要结合变量。star_cost 和 variants 仅部分卡牌提供。MAD_SCIENCE 展示了按类型组织的 variants 及嵌套 riders 数组。
- 遗物 tier 与药水 rarity 分开读取。counter 不等同通用触发条件。图片字段仅为引用，不随样本复制资源。
- 事件 choices 保留顺序。STS1 的 outcome 和 description 在选项内均为空串，不能据此判断无效果。STS2 还需处理 pages、references、relic_pools 和空 choices。
- samples 仅供本机检查，已加入忽略规则。正式导入请使用上表原文件。

## 全量字段统计

### STS1 · cards（360 条）

本地样本 `samples/sts1/cards.json`，ID 为 BASH、BACKFLIP、ACCURACY、COLLECT、BACKSTAB。

|字段路径|非空类型及出现次数|显式 null|缺键|空串或空容器|
|---|---|---:|---:|---:|
|`id`|string × 360|0|0|0|
|`name`|string × 360|0|0|0|
|`description`|string × 360|0|0|1|
|`cost`|integer × 360|0|0|0|
|`type`|string × 360|0|0|0|
|`rarity`|string × 360|0|0|0|
|`target`|string × 360|0|0|0|
|`color`|string × 360|0|0|0|
|`damage`|integer × 118|242|0|0|
|`block`|integer × 50|310|0|0|
|`magic_number`|integer × 177|183|0|0|
|`hit_count`|integer × 13|347|0|0|
|`exhaust`|boolean × 360|0|0|0|
|`ethereal`|boolean × 360|0|0|0|
|`innate`|boolean × 360|0|0|0|
|`retain`|boolean × 360|0|0|0|
|`self_retain`|boolean × 360|0|0|0|
|`purge_on_use`|boolean × 360|0|0|0|
|`tags`|array × 360|0|0|332|
|`tags[]`|string × 32|0|—|—|
|`keywords`|array × 360|0|0|360|
|`upgrade`|object × 360|0|0|0|
|`upgrade.cost`|integer × 42|318|0|0|
|`upgrade.damage`|string × 105|255|0|0|
|`upgrade.block`|string × 47|313|0|0|
|`upgrade.magic_number`|string × 136|224|0|0|
|`upgrade.description`|string × 359|1|0|0|

### STS1 · relics（181 条）

本地样本 `samples/sts1/relics.json`，ID 为 AKABEKO、ANCIENT_TEA_SET、ASTROLABE、SHURIKEN。

|字段路径|非空类型及出现次数|显式 null|缺键|空串或空容器|
|---|---|---:|---:|---:|
|`id`|string × 181|0|0|0|
|`name`|string × 181|0|0|0|
|`description`|string × 181|0|0|0|
|`flavor`|string × 181|0|0|0|
|`tier`|string × 181|0|0|0|
|`color`|string × 11|170|0|0|
|`counter`|integer × 28|153|0|0|
|`image_url`|仅见 null|181|0|0|
|`icon`|string × 181|0|0|0|

### STS1 · potions（42 条）

本地样本 `samples/sts1/potions.json`，ID 为 AMBROSIA、ANCIENT_POTION、ATTACKPOTION、FIRE_POTION。

|字段路径|非空类型及出现次数|显式 null|缺键|空串或空容器|
|---|---|---:|---:|---:|
|`id`|string × 42|0|0|0|
|`name`|string × 42|0|0|0|
|`description`|string × 42|0|0|0|
|`rarity`|string × 42|0|0|0|
|`color`|仅见 null|42|0|0|
|`is_thrown`|boolean × 42|0|0|0|
|`target`|string × 42|0|0|0|
|`image_url`|仅见 null|42|0|0|
|`icon`|string × 42|0|0|0|

### STS1 · events（52 条）

本地样本 `samples/sts1/events.json`，ID 为 NOTEFORYOURSELF、BACK_TO_BASICS、BIG_FISH、DEAD_ADVENTURER。

|字段路径|非空类型及出现次数|显式 null|缺键|空串或空容器|
|---|---|---:|---:|---:|
|`id`|string × 52|0|0|0|
|`name`|string × 52|0|0|0|
|`act`|string × 52|0|0|0|
|`description`|string × 52|0|0|0|
|`choices`|array × 52|0|0|0|
|`choices[]`|object × 154|0|—|—|
|`choices[].option`|string × 154|0|0|0|
|`choices[].description`|string × 154|0|0|154|
|`choices[].outcome`|string × 154|0|0|154|
|`image_url`|仅见 null|52|0|0|

### STS2 · cards（577 条）

本地样本 `samples/sts2/cards.json`，ID 为 ABRASIVE、ASTRAL_PULSE、CASCADE、ASCENDERS_BANE、MAD_SCIENCE。

|字段路径|非空类型及出现次数|显式 null|缺键|空串或空容器|
|---|---|---:|---:|---:|
|`id`|string × 577|0|0|0|
|`name`|string × 577|0|0|0|
|`cost`|integer × 547|30|0|0|
|`type`|string × 577|0|0|0|
|`rarity`|string × 577|0|0|0|
|`target`|string × 577|0|0|0|
|`color`|string × 577|0|0|0|
|`keywords`|array × 577|0|0|422|
|`keywords[]`|string × 177|0|—|—|
|`tags`|array × 577|0|0|531|
|`tags[]`|string × 47|0|—|—|
|`vars`|object × 577|0|0|83|
|`vars.power_thorns`|integer × 2|0|575|0|
|`vars.power_dexterity`|integer × 5|0|572|0|
|`vars.accelerant`|integer × 1|0|576|0|
|`vars.power_accuracy`|integer × 1|0|576|0|
|`vars.cards`|integer × 81|0|496|0|
|`vars.damage`|integer × 171|0|406|0|
|`vars.energy`|integer × 43|0|534|0|
|`vars.power_afterimage`|integer × 1|0|576|0|
|`vars.summon`|integer × 10|0|567|0|
|`vars.power_intangible`|integer × 2|0|575|0|
|`vars.block`|integer × 71|0|506|0|
|`vars.power_arsenal`|integer × 1|0|576|0|
|`vars.extra_damage`|integer × 19|0|558|0|
|`vars.calculation_base`|integer × 43|0|534|0|
|`vars.power_vulnerable`|integer × 16|0|561|0|
|`vars.hp_loss`|integer × 10|0|567|0|
|`vars.calculation_extra`|integer × 23|0|554|0|
|`vars.power_focus`|integer × 5|0|572|0|
|`vars.power_biased_cognition`|integer × 1|0|576|0|
|`vars.forge`|integer × 10|0|567|0|
|`vars.stars_var`|integer × 11|0|566|0|
|`vars.power_black_hole`|integer × 1|0|576|0|
|`vars.blur`|integer × 1|0|576|0|
|`vars.osty_damage`|integer × 10|0|567|0|
|`vars.extra_cost`|integer × 1|0|576|0|
|`vars.repeat`|integer × 24|0|553|0|
|`vars.power_poison`|integer × 6|0|571|0|
|`vars.power_strength`|integer × 12|0|565|0|
|`vars.max_hp`|integer × 2|0|575|0|
|`vars.power_buffer`|integer × 1|0|576|0|
|`vars.orb_slots`|integer × 1|0|576|0|
|`vars.skills`|integer × 1|0|576|0|
|`vars.power_calcify`|integer × 1|0|576|0|
|`vars.block_for_stars`|integer × 1|0|576|0|
|`vars.increase`|integer × 6|0|571|0|
|`vars.colossus`|integer × 1|0|576|0|
|`vars.power_weak`|integer × 14|0|563|0|
|`vars.power_consuming_shadow`|integer × 1|0|576|0|
|`vars.power_coolant`|integer × 1|0|576|0|
|`vars.corrosive_wave`|integer × 1|0|576|0|
|`vars.power`|integer × 10|0|567|0|
|`vars.power_countdown`|integer × 1|0|576|0|
|`vars.creative_ai`|integer × 1|0|576|0|
|`vars.power_crimson_mantle`|integer × 1|0|576|0|
|`vars.power_cruelty`|integer × 1|0|576|0|
|`vars.strength_loss`|integer × 7|0|570|0|
|`vars.power_danse_macabre`|integer × 1|0|576|0|
|`vars.power_doom`|integer × 5|0|572|0|
|`vars.power_debilitate`|integer × 1|0|576|0|
|`vars.gold`|integer × 4|0|573|0|
|`vars.power_devour_life`|integer × 1|0|576|0|
|`vars.power_disintegration`|integer × 1|0|576|0|
|`vars.strength_per_vulnerable`|integer × 1|0|576|0|
|`vars.echo_form`|integer × 1|0|576|0|
|`vars.power_envenom`|integer × 1|0|576|0|
|`vars.equilibrium`|integer × 1|0|576|0|
|`vars.power_plating`|integer × 3|0|574|0|
|`vars.shivs`|integer × 3|0|574|0|
|`vars.extra_block`|integer × 1|0|576|0|
|`vars.power_feral`|integer × 1|0|576|0|
|`vars.enemy_strength`|integer × 1|0|576|0|
|`vars.damage_back`|integer × 1|0|576|0|
|`vars.play_max`|integer × 1|0|576|0|
|`vars.stars_per_turn`|integer × 1|0|576|0|
|`vars.put_back`|integer × 2|0|575|0|
|`vars.block_next_turn`|integer × 1|0|576|0|
|`vars.combats`|integer × 1|0|576|0|
|`vars.power_hailstorm`|integer × 1|0|576|0|
|`vars.power_star_next_turn`|integer × 1|0|576|0|
|`vars.replay`|integer × 1|0|576|0|
|`vars.power_inferno`|integer × 1|0|576|0|
|`vars.power_iteration`|integer × 1|0|576|0|
|`vars.power_juggernaut`|integer × 1|0|576|0|
|`vars.power_knockdown`|integer × 1|0|576|0|
|`vars.power_lethality`|integer × 1|0|576|0|
|`vars.power_lightning_rod`|integer × 1|0|576|0|
|`vars.loop`|integer × 1|0|576|0|
|`vars.wisdom_cards`|integer × 1|0|576|0|
|`vars.violence_hits`|integer × 1|0|576|0|
|`vars.curious_reduction`|integer × 1|0|576|0|
|`vars.energized_energy`|integer × 1|0|576|0|
|`vars.power_mind_rot`|integer × 1|0|576|0|
|`vars.power_neurosurge`|integer × 1|0|576|0|
|`vars.doom_threshold`|integer × 1|0|576|0|
|`vars.heal`|integer × 2|0|575|0|
|`vars.poison_per_turn`|integer × 1|0|576|0|
|`vars.attacks`|integer × 1|0|576|0|
|`vars.power_outbreak`|integer × 1|0|576|0|
|`vars.card_play`|integer × 1|0|576|0|
|`vars.panache_damage`|integer × 1|0|576|0|
|`vars.turns`|integer × 3|0|574|0|
|`vars.power_parry`|integer × 1|0|576|0|
|`vars.power_vigor`|integer × 2|0|575|0|
|`vars.power_phantom_blades`|integer × 1|0|576|0|
|`vars.power_prep_time`|integer × 1|0|576|0|
|`vars.power_rolling_boulder`|integer × 1|0|576|0|
|`vars.increment_amount`|integer × 1|0|576|0|
|`vars.power_sentry_mode`|integer × 1|0|576|0|
|`vars.power_serpent_form`|integer × 1|0|576|0|
|`vars.frail`|integer × 1|0|576|0|
|`vars.enemy_strength_loss`|integer × 1|0|576|0|
|`vars.player_strength_loss`|integer × 1|0|576|0|
|`vars.power_sic_em`|integer × 1|0|576|0|
|`vars.power_signal_boost`|integer × 1|0|576|0|
|`vars.power_sleight_of_flesh`|integer × 1|0|576|0|
|`vars.power_sloth`|integer × 1|0|576|0|
|`vars.power_smokestack`|integer × 1|0|576|0|
|`vars.power_sneaky`|integer × 1|0|576|0|
|`vars.power_speedster`|integer × 1|0|576|0|
|`vars.power_spinner`|integer × 1|0|576|0|
|`vars.block_on_exhaust`|integer × 1|0|576|0|
|`vars.power_storm`|integer × 1|0|576|0|
|`vars.power_strangle`|integer × 1|0|576|0|
|`vars.power_sword_sage`|integer × 1|0|576|0|
|`vars.bomb_damage`|integer × 1|0|576|0|
|`vars.power_thunder`|integer × 1|0|576|0|
|`vars.power_void_form`|integer × 1|0|576|0|
|`vars.power_waste_away`|integer × 1|0|576|0|
|`vars.retain_amount`|integer × 1|0|576|0|
|`vars.power_wraith_form`|integer × 1|0|576|0|
|`upgrade`|object × 577|0|0|36|
|`upgrade.thorns`|integer × 2|0|575|0|
|`upgrade.accelerant`|integer × 1|0|576|0|
|`upgrade.description`|string × 97|0|480|0|
|`upgrade.accuracy`|integer × 1|0|576|0|
|`upgrade.cards`|integer × 48|0|529|0|
|`upgrade.damage`|integer × 155|0|422|0|
|`upgrade.energy`|integer × 23|0|554|0|
|`upgrade.add_keywords`|array × 27|0|550|0|
|`upgrade.add_keywords[]`|string × 27|0|—|—|
|`upgrade.summon`|integer × 10|0|567|0|
|`upgrade.cost`|integer × 57|0|520|0|
|`upgrade.dexterity`|integer × 4|0|573|0|
|`upgrade.remove_keywords`|array × 22|0|555|0|
|`upgrade.remove_keywords[]`|string × 22|0|—|—|
|`upgrade.extra_damage`|integer × 11|0|566|0|
|`upgrade.vulnerable`|integer × 10|0|567|0|
|`upgrade.block`|integer × 68|0|509|0|
|`upgrade.calculation_base`|integer × 10|0|567|0|
|`upgrade.calculation_extra`|integer × 1|0|576|0|
|`upgrade.focus`|integer × 3|0|574|0|
|`upgrade.black_hole`|integer × 1|0|576|0|
|`upgrade.osty_damage`|integer × 10|0|567|0|
|`upgrade.repeat`|integer × 10|0|567|0|
|`upgrade.strength`|integer × 12|0|565|0|
|`upgrade.poison`|integer × 5|0|572|0|
|`upgrade.buffer`|integer × 1|0|576|0|
|`upgrade.forge`|integer × 9|0|568|0|
|`upgrade.skills`|integer × 1|0|576|0|
|`upgrade.calcify`|integer × 1|0|576|0|
|`upgrade.block_for_stars`|integer × 1|0|576|0|
|`upgrade.increase`|integer × 6|0|571|0|
|`upgrade.stars`|integer × 4|0|573|0|
|`upgrade.coolant`|integer × 1|0|576|0|
|`upgrade.corrosive_wave`|integer × 1|0|576|0|
|`upgrade.countdown`|integer × 1|0|576|0|
|`upgrade.crimson_mantle`|integer × 1|0|576|0|
|`upgrade.cruelty`|integer × 1|0|576|0|
|`upgrade.strength_loss`|integer × 6|0|571|0|
|`upgrade.danse_macabre`|integer × 1|0|576|0|
|`upgrade.doom`|integer × 5|0|572|0|
|`upgrade.debilitate`|integer × 1|0|576|0|
|`upgrade.devour_life`|integer × 1|0|576|0|
|`upgrade.envenom`|integer × 1|0|576|0|
|`upgrade.plating`|integer × 3|0|574|0|
|`upgrade.power`|integer × 6|0|571|0|
|`upgrade.shivs`|integer × 1|0|576|0|
|`upgrade.extra_block`|integer × 1|0|576|0|
|`upgrade.max_hp`|integer × 1|0|576|0|
|`upgrade.damage_back`|integer × 1|0|576|0|
|`upgrade.play_max`|integer × 1|0|576|0|
|`upgrade.stars_per_turn`|integer × 1|0|576|0|
|`upgrade.block_next_turn`|integer × 1|0|576|0|
|`upgrade.weak`|integer × 6|0|571|0|
|`upgrade.hailstorm`|integer × 1|0|576|0|
|`upgrade.gold`|integer × 2|0|575|0|
|`upgrade.hp_loss`|integer × 1|0|576|0|
|`upgrade.star_next_turn`|integer × 1|0|576|0|
|`upgrade.replay`|integer × 1|0|576|0|
|`upgrade.inferno`|integer × 1|0|576|0|
|`upgrade.iteration`|integer × 1|0|576|0|
|`upgrade.juggernaut`|integer × 1|0|576|0|
|`upgrade.knockdown`|integer × 1|0|576|0|
|`upgrade.lethality`|integer × 1|0|576|0|
|`upgrade.loop`|integer × 1|0|576|0|
|`upgrade.heal`|integer × 2|0|575|0|
|`upgrade.poison_per_turn`|integer × 1|0|576|0|
|`upgrade.attacks`|integer × 1|0|576|0|
|`upgrade.outbreak`|integer × 1|0|576|0|
|`upgrade.panache_damage`|integer × 1|0|576|0|
|`upgrade.parry`|integer × 1|0|576|0|
|`upgrade.vigor`|integer × 2|0|575|0|
|`upgrade.phantom_blades`|integer × 1|0|576|0|
|`upgrade.prep_time`|integer × 1|0|576|0|
|`upgrade.rolling_boulder`|integer × 1|0|576|0|
|`upgrade.serpent_form`|integer × 1|0|576|0|
|`upgrade.enemy_strength_loss`|integer × 1|0|576|0|
|`upgrade.sic_em`|integer × 1|0|576|0|
|`upgrade.sleight_of_flesh`|integer × 1|0|576|0|
|`upgrade.smokestack`|integer × 1|0|576|0|
|`upgrade.sneaky`|integer × 1|0|576|0|
|`upgrade.block_on_exhaust`|integer × 1|0|576|0|
|`upgrade.storm`|integer × 1|0|576|0|
|`upgrade.strangle`|integer × 1|0|576|0|
|`upgrade.bomb_damage`|integer × 1|0|576|0|
|`upgrade.thunder`|integer × 1|0|576|0|
|`upgrade.retain_amount`|integer × 1|0|576|0|
|`upgrade.intangible`|integer × 1|0|576|0|
|`description`|string × 577|0|0|13|
|`image_url`|string × 577|0|0|0|
|`description_template`|string × 319|0|258|0|
|`star_cost`|integer × 21|0|556|0|
|`customizable`|boolean × 1|0|576|0|
|`variants`|object × 1|0|576|0|
|`variants.Attack`|object × 1|0|0|0|
|`variants.Attack.description`|string × 1|0|0|0|
|`variants.Attack.image`|string × 1|0|0|0|
|`variants.Attack.riders`|array × 1|0|0|0|
|`variants.Attack.riders[]`|object × 3|0|—|—|
|`variants.Attack.riders[].name`|string × 3|0|0|0|
|`variants.Attack.riders[].description`|string × 3|0|0|0|
|`variants.Skill`|object × 1|0|0|0|
|`variants.Skill.description`|string × 1|0|0|0|
|`variants.Skill.image`|string × 1|0|0|0|
|`variants.Skill.riders`|array × 1|0|0|0|
|`variants.Skill.riders[]`|object × 3|0|—|—|
|`variants.Skill.riders[].name`|string × 3|0|0|0|
|`variants.Skill.riders[].description`|string × 3|0|0|0|
|`variants.Power`|object × 1|0|0|0|
|`variants.Power.description`|string × 1|0|0|0|
|`variants.Power.image`|string × 1|0|0|0|
|`variants.Power.riders`|array × 1|0|0|0|
|`variants.Power.riders[]`|object × 3|0|—|—|
|`variants.Power.riders[].name`|string × 3|0|0|0|
|`variants.Power.riders[].description`|string × 3|0|0|0|

### STS2 · relics（296 条）

本地样本 `samples/sts2/relics.json`，ID 为 AKABEKO、ALCHEMICAL_COFFER、ANCHOR、SHURIKEN。

|字段路径|非空类型及出现次数|显式 null|缺键|空串或空容器|
|---|---|---:|---:|---:|
|`id`|string × 296|0|0|0|
|`name`|string × 296|0|0|0|
|`description`|string × 296|0|0|0|
|`tier`|string × 296|0|0|0|
|`color`|string × 296|0|0|0|

### STS2 · potions（63 条）

本地样本 `samples/sts2/potions.json`，ID 为 ASHWATER、ATTACK_POTION、BEETLE_JUICE、BLOCK_POTION。

|字段路径|非空类型及出现次数|显式 null|缺键|空串或空容器|
|---|---|---:|---:|---:|
|`id`|string × 63|0|0|0|
|`name`|string × 63|0|0|0|
|`description`|string × 63|0|0|0|
|`rarity`|string × 63|0|0|0|
|`color`|string × 63|0|0|0|
|`target`|string × 63|0|0|0|

### STS2 · events（66 条）

本地样本 `samples/sts2/events.json`，ID 为 ABYSSAL_BATHS、COLOSSAL_FLOWER、DARV、AMALGAMATOR。

|字段路径|非空类型及出现次数|显式 null|缺键|空串或空容器|
|---|---|---:|---:|---:|
|`id`|string × 66|0|0|0|
|`name`|string × 66|0|0|0|
|`act`|string × 66|0|0|0|
|`description`|string × 66|0|0|0|
|`choices`|array × 66|0|0|11|
|`choices[]`|object × 153|0|—|—|
|`choices[].name`|string × 153|0|0|0|
|`choices[].description`|string × 153|0|0|2|
|`choices[].references`|array × 49|0|104|0|
|`choices[].references[]`|object × 50|0|—|—|
|`choices[].references[].type`|string × 50|0|0|0|
|`choices[].references[].id`|string × 50|0|0|0|
|`choices[].references[].name`|string × 50|0|0|0|
|`choices[].outcome`|string × 93|0|60|0|
|`choices[].locked`|string × 19|0|134|0|
|`choices[].relic_id`|string × 28|0|125|0|
|`choices[].pool`|string × 28|0|125|0|
|`flavor_sequences`|object × 1|0|65|0|
|`flavor_sequences.LINGER`|array × 1|0|0|0|
|`flavor_sequences.LINGER[]`|string × 9|0|—|—|
|`pages`|array × 3|0|63|0|
|`pages[]`|object × 7|0|—|—|
|`pages[].label`|string × 7|0|0|0|
|`pages[].choices`|array × 7|0|0|0|
|`pages[].choices[]`|object × 22|0|—|—|
|`pages[].choices[].name`|string × 22|0|0|0|
|`pages[].choices[].description`|string × 22|0|0|0|
|`pages[].choices[].references`|array × 1|0|21|0|
|`pages[].choices[].references[]`|object × 1|0|—|—|
|`pages[].choices[].references[].type`|string × 1|0|0|0|
|`pages[].choices[].references[].id`|string × 1|0|0|0|
|`pages[].choices[].references[].name`|string × 1|0|0|0|
|`pages[].choices[].pool`|string × 9|0|13|0|
|`pages[].description`|string × 3|0|4|0|
|`type`|string × 9|0|57|0|
|`relic_pools`|array × 7|0|59|0|
|`relic_pools[]`|object × 18|0|—|—|
|`relic_pools[].name`|string × 18|0|0|0|
|`relic_pools[].relics`|array × 18|0|0|0|
|`relic_pools[].relics[]`|string × 72|0|—|—|
|`references`|array × 10|0|56|0|
|`references[]`|object × 51|0|—|—|
|`references[].type`|string × 51|0|0|0|
|`references[].id`|string × 51|0|0|0|
|`references[].name`|string × 51|0|0|0|
