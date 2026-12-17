# Spire Archive 数据审计 · 2026-12-17

**可开始分版本试导入。** 原库适合卡牌、遗物、药水基础查询。STS2 原库接近 0.107.1，不能代表当前测试版。新生成的 0.115.0 有职业识别和文本解析缺陷，暂不切换线上读取路径。未建库、未改业务、未提交或推送。

## 1. 项目和来源

Astro 项目通过 src/lib/data.ts 消费 data 下的 JSON，public/images 存静态资源，parsers 分代维护，docs 存文档。无需启动网页即可读取。Git 首次 status 返回 bad object HEAD（14e05c09），本地 pack 目录有 idx/rev，未见对应 pack。无法判断暂存区与提交的差异或可靠追溯提交日期。diff-files 显示 7 项差异，包括 STS2 cards.json、localization/zh.json 和 5 个前端文件，另见 7 个未跟踪的源码或测试文件。未修复 Git 或重置文件。

- STS1 来自 Steam SlayTheSpire/desktop-1.0.jar，安装 build 10180494。原流程需要反编译 Java 和本地化目录，parse_all.py 支持 --source-dir、--localization-dir、--data-dir，之后 build_events.py、build_localization.cjs 等补充事件、语言及数值。此次只读对照 JAR，未证明原库对应的精确版本，也未发现足以要求覆盖的版本证据。
- STS2 来自 D:/steam/steamapps/common/Slay the Spire 2。release_info.json 为 v0.115.0、5b7e59a8、2026-12-10 UTC，Steam 清单 public-beta、build 27301894，与 [12 月 11 日官方测试版公告](https://store.steampowered.com/news/app/2868840/view/737064457493021249) 一致。未将其认定为稳定版。原脚本处理本地安装，无需从第三方下载实体库。事件解析含手写规则，输出并非全部来自游戏原文。

## 2. 文件索引与数量

[机器可读索引](AGENT_DATA_INDEX.json) 逐文件列出 dataset、路径、记录数、形状、当地修改时间及 SHA-256。相对路径从仓库根解析，beta 使用本机绝对路径。根目录分别为 data/sts1、data/sts2、D:/Projects/spire-audit-20261217/data/sts2。下表每个数字对应一个同名 .json，横线表示无文件。数组计元素，对象计顶层键（mechanics、relic_values 等不是实体数），语言文件计各分区键数之和。

|文件|STS1|STS2 原库|beta 工作副本|
|---|---:|---:|---:|
|achievements|4|0|0|
|blights|13|0|0|
|card_powers|66|239|239|
|cards|360|577|717|
|changelog|—|2|3|
|characters|4|5|7|
|enchantments|—|22|22|
|events|52|66|71|
|keywords|48|7|7|
|mechanics|7|7|7|
|monsters|68|111|113|
|orbs|5|0|0|
|patch_notes|—|122|131|
|potions|42|63|67|
|powers|146|241|285|
|relic_values|2|—|—|
|relics|181|296|315|
|stances|4|0|0|

STS1 共 28 文件（15 主文件、13 语言），STS2 每份 55 文件（17 主文件、13 语言、25 历史）。localization/{en,zh}.json 等以类别和 ID 分区，中文分别有 1013、1403、1617 项。history/versions.json 登记 0.99.1（03-12）、0.103.2（04-20）、0.107.1（06-18），均为 2026 年，每版 8 个实体文件，明细见索引。候选的历史沿用原库，不重复入库。

原库文件 mtime 均为 2026-08-30，例外为 STS2 cards 09-01、中文 09-07。时间可能来自检出。原库补丁最新 06-18。与 0.107.1 比较，卡牌、遗物 ID 集完全一致，遗物内容一致，仅 BORROWED_TIME 的 upgrade 有变化。不能用快照覆盖本地修订。

## 3. 质量检查

138 份 JSON 均可解析，未检出重复对象键。下表检查主文件中有 id 的数组。空字段包括 null、空字符串、空数组和空对象，零值保留。中文缺/多按 ID 差集统计，中文空名及描述含左花括号仅查交集。URL 列为缺文件数/非空 image_url 数，末列按原库同类目录、文件主名与 ID 忽略大小写匹配，仅供排查。无图类别和别名均会导致不匹配。

|库|实体|重复ID|空ID|抽查字段空值数|中文缺|中文多|中文空名|中文含括号|URL缺/总|未匹配图名|
|---|---|---:|---:|---|---:|---:|---:|---:|---:|---:|
|sts1|achievements|0|0|description=4|-|-|0|0|0/0|4|
|sts1|blights|0|0|description=13|-|-|0|0|0/0|13|
|sts1|cards|0|0|description=1|1|64|0|0|0/0|2|
|sts1|characters|0|0|0|0|0|0|0|0/0|1|
|sts1|events|0|0|0|0|0|0|0|0/0|42|
|sts1|keywords|0|0|0|0|0|0|0|0/0|48|
|sts1|monsters|0|0|name=2,min_hp=2,max_hp=2,moves=2|2|3|0|0|0/0|49|
|sts1|orbs|0|0|description=5|-|-|0|0|0/0|5|
|sts1|potions|0|0|0|0|3|0|0|0/0|0|
|sts1|powers|0|0|0|4|35|0|0|0/0|87|
|sts1|relics|0|0|0|0|14|0|0|0/0|128|
|sts1|stances|0|0|name=1,description=4|-|-|0|0|0/0|4|
|sts2|cards|0|0|cost=30,description=13,upgrade=36|0|0|0|0|0/577|0|
|sts2|characters|0|0|0|0|0|0|0|0/0|0|
|sts2|enchantments|0|0|0|0|0|0|0|0/0|1|
|sts2|events|0|0|choices=11|0|0|0|0|0/0|11|
|sts2|keywords|0|0|0|0|0|0|0|0/0|7|
|sts2|monsters|0|0|moves=22|0|15|0|0|0/0|111|
|sts2|potions|0|0|0|0|0|0|0|0/0|0|
|sts2|powers|0|0|0|0|0|3|0|0/0|4|
|sts2|relics|0|0|0|0|0|0|0|0/0|0|
|beta|cards|0|0|cost=33,description=14,upgrade=40|0|0|1|25|141/717|141|
|beta|characters|0|0|0|2|0|0|0|0/0|2|
|beta|enchantments|0|0|0|0|0|0|0|0/0|1|
|beta|events|0|0|choices=11|0|0|0|1|0/0|16|
|beta|keywords|0|0|0|0|0|0|0|0/0|7|
|beta|monsters|0|0|moves=24|0|15|0|0|0/0|113|
|beta|potions|0|0|0|0|0|0|0|0/0|4|
|beta|powers|0|0|0|0|0|4|6|0/0|50|
|beta|relics|0|0|0|0|0|0|0|0/0|19|

- 英文主表保留 name，关键词用 names。三份卡牌英文名重复超额数为 6、8、10，遗物均为 0。三份起始牌组均能关联卡牌。STS1 初始遗物用英文名，STS2 用 ID。不能按名称去重。跨版本 ID 需跟踪增删，不能自动假设改名。
- STS1 对照 JAR 英文 NAME，卡牌命中 359/360、遗物 181/181、药水 42/42、事件 52/52。原文键分别为 423、195、45、54，含额外条目，不能据此推断实装总数。IMPULSE 无描述且缺中文，HEXAGHOSTBODY、HEXAGHOSTORB 缺名和血量。成就含 AchievementGrid 等疑似类名，4 项描述全空。暂隔离。
- STS2 两份分别有 13、15 条中文卡牌描述为空。诅咒、状态等可能天然无费用或依赖关键词。不要将 null 变成 0。STS1 upgrade 可含完整描述及字符串增量，STS2 依赖 vars、模板和增量，需按版本验证。事件 choices 可能只含选项文本，outcome 可空，另查 pages、flavor_sequences。怪物 moves、move_pattern、血量可用于展示，无法据此保证完整 AI。7 条关键词不足以证明全部机制覆盖。
- 图片目录 STS1 有 1319 文件，STS2 有 2099 文件，含缩略图和 UI。STS2 原库 577 个卡牌路径全部存在，候选缺 141 个，原库无独立 monsters 图片目录。未逐图确认画面或别名。未进行全语言站点 API 测试。

## 4. 更新和复现

工作区 W 为 D:/Projects/spire-audit-20261217。先复制 data 至 W/backup，最终逐文件核对 83 份原始 JSON 与备份字节一致。W/data 为独立工作副本。原命令为 bash parsers/sts2/extract_game_data.sh 后接 bash parsers/sts2/update.sh。前者默认 GDRE macOS 应用，Windows 本次改用 W/extract.py 只读提取 PCK 内 915 个本地化 JSON/Markdown，逐项校验内置 MD5。使用独立 W/tools 下的 ilspycmd 9.1.0.7988 反编译同版 DLL。未添加项目依赖。

复跑时在新的工作目录复制原库 data、parsers、package.json 以及 W 的 extract.py、pipeline.py 和工具目录。从原仓库根执行新目录的 extract.py（先准备 backup 副本），再进入新目录运行以下 PowerShell。脚本绑定本机安装路径，换版本需先核验 release_info、清单和输入，使用空提取目录。

~~~powershell
$env:DOTNET_ROLL_FORWARD='Major'
./tools/ilspycmd.exe -p -o ./decompiled 'D:/steam/steamapps/common/Slay the Spire 2/data_sts2_windows_x86_64/sts2.dll'
$env:STS2_PCK_DIR="$PWD/pck"
$env:STS2_DECOMPILED_DIR="$PWD/decompiled"
$env:PYTHONUTF8='1'
$env:PYTHONHASHSEED='0'
python pipeline.py
~~~

按 update.sh 实际顺序执行 1–12 步，解析实体、事件、怪物、变量、13 种语言、古神描述、补丁和差异，日志见 W/step1.log 至 step12.log。未执行 13 图片和 14 字体步骤，未解出 GDRE 图像。首次复跑 cards、changelog 有差异，观察到 CHO_CHORUS 标签顺序变化。固定哈希种子后连续两轮 12 步退出码均为 0，55 文件逐字节一致。此结论限于当前工具和输入。

下面是 12 月 17 日重建实体与原库的 ID 对照。改动按同 ID 对象不等计算，含解析和排序差异。仅旧库存在的条目仍保留在原库。

|类别|新增|仅旧库|同 ID 改动|
|---|---:|---:|---:|
|cards|141|1|100|
|characters|2|0|0|
|enchantments|0|0|1|
|events|5|0|7|
|keywords|0|0|0|
|monsters|2|0|12|
|potions|4|0|23|
|powers|46|2|15|
|relics|19|0|22|

补丁增至 131 条，最新源文件 2026_12_10.md。changelog 新增 current 比较，未创建正式快照。achievements、blights、orbs、stances、card_powers 被脚本跳过，mechanics 沿用旧文件，均不能标为已更新。第一步的 73 个事件经后处理最终为 71 个。

**候选暂缓发布。** SCARE 仅旧库有。91 张卡 color 为 unknown，FOOL、ROTATING_CHARACTER 缺中文映射，后者 hp=1，不能把 7 条都当可玩职业。DINGY_DAGGER 缺中文名，25 条中文卡牌描述含花括号。原库中文及卡牌有本地修改，未向新版本自动移植。

## 5. Java 和 PostgreSQL

1. Java 用 Jackson 按索引校验哈希，按 UTF-8 读 JsonNode。先选一个 dataset，只读取根级 cards、relics、potions，然后按 localization/zh.json → 类别 → 原样 ID 查中文，缺失时回退英文并记录。禁止递归合并 history 和 beta。
2. 建议未来建立 dataset_release（game、branch、version、build、source_hash、extracted_at、审核状态），entity（release_id、kind、source_id、name_en、raw_jsonb），唯一键为后三个身份维度 release_id、kind、source_id。版本未证实的原库以快照哈希标识。另建 entity_text（entity_id、locale、name、description、raw_jsonb），唯一键为实体和语言。保留源文件及哈希以便精确回放。
3. card 存 color/type/rarity/cost，relic 存 tier/color，potion 存 rarity/target，character 存 hp/energy，monster 存血量范围与 act。起始牌组用 character_card 加数量，初始遗物先校验映射。event_choice、monster_move 保留顺序，card_power 关联需重新校验。升级、模板、变量、嵌套事件、行为模式及未知字段保留 JSONB。
4. B-tree 索引覆盖版本与实体 ID、语言与名称、职业与费用、稀有度、关联外键。按实际查询再考虑 JSONB GIN。先暂存、检查重复和孤儿、隔离异常，再事务发布。RAG 按版本、语言、实体切分已审核的效果、事件分支、机制和补丁，保留源路径。费用、数值和关联优先 SQL，未解析占位符不进入向量库。

## 6. 待办

优先恢复可验证的 Git 历史并核对本地改动，确认 Agent 默认分支。核实新职业和内部模型、SCARE 去向、升级差异、事件及怪物缺项。补齐图像提取后在隔离环境运行 sync_images 和 parsers/validate.py 双游戏 --all-langs（需本地 4321 服务）。STS1 如需版本认证，再对同一 JAR 完整反编译重建对照。发布前保留候选、原库和来源证据，避免将本地游戏文件及反编译源码随文档分发。
