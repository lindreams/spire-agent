# 数据来源与可靠性 · 2026-12-17

仅核验本地字段和公开页面，未上传战绩、安装统计模组或批量下载社区数据。可访问、可调用 API 和获准批量再分发是不同问题。未知项暂按人工核对处理。托管平台 API 不等于游戏数据接口。

|来源与性质|可取内容与可信边界|频率和版本|API|自动获取条件|
|---|---|---|---|---|
|官方安装 D:/steam/steamapps/common/SlayTheSpire/desktop-1.0.jar|英文及本地化、Java 逻辑。原文可含未使用资源|随补丁，build 10180494|本地文件|可本地读取，分发许可未知|
|官方安装同目录 Slay the Spire 2 下 PCK、DLL、release_info.json 与 [Steam 公告](https://store.steampowered.com/news/app/2868840/view/737064457493021249)|同版模板和逻辑优先，公告只证实变更，无法代替完整实体|随补丁，public-beta 0.115.0|本地文件，未确认官方实体 API|已本地提取，外传授权未知|
|[Spire Archive](https://github.com/nkhoit/spire-archive) 与本地 parsers|社区解析，双代 JSON、历史、多语言。含手写补充及跳过项|随维护更新，无固定周期，本地日期见审计|仓库 public/openapi.yaml，线上可用性未测|本地可复跑，远程批量许可未知|
|官方生成的本机 runs、history，路径见下|能证明记录中的选择和结果，不代表总体|按对局写入，版本混合|本地 JSON|仅本地分析，未授权上传|
|[社区 Wiki](https://slaythespire.wiki.gg/)|双代规则、交互和攻略线索，核对页面所属代及修订记录。未确认官方维护|志愿编辑，可能滞后|本站接口未验证|批量许可未知，先人工核对并记录修订链接|
|[Spire Codex 仓库](https://github.com/ptrlrd/spire-codex) 与 [数据目录](https://slaythespire.dev/datasets/)|STS2 多语言、遭遇、事件树、怪物状态机，可交叉核验。与 Archive 同源于游戏，解析可能有共同误差|按版本导出，是否跟上 0.115.0 未核实|目录列 /api/exports/{lang}，未验证在线响应|批量条款和限流未知，先查允许范围|
|[Spire Codex 统计](https://spire-codex.com/stats/cards) 与 [项目说明](https://github.com/ptrlrd/spire-codex)|STS2 按席位统计选取、持有、胜率和区间。以仓库说明为据，未验证实时样本|刷新周期未知，需锁定补丁和筛选条件|项目有 API，统计批量端点未核实|未知，先核对指标定义|
|[MaT1g3R 战绩](https://github.com/MaT1g3R/Slay-the-Spire-data)|STS1 主播样本，可测解析器，不能推广到全部玩家|分批，逐局看 build_version|GitHub 文件，无专用 API 确认|目录标 Apache-2.0，仍需确认战绩授权范围和个人信息处理|
|[Fox Row 分析](https://foxrow.com/slay-the-spire-statistical-analysis) 与 [数据目录](https://slaythespire.dev/datasets/)|STS1 早期 Mega Crit 历史样本说明，适合研究偏差，未取得原包|目录标 2018–2020，不能代表当前|未确认稳定官方下载或 API|原包可用性及许可未知|
|[dood 数据披露](https://dood.gg/en/slay-the-spire-2/mod/)|STS2 社区选牌、协同评分线索，作者评分非规则，存在身份信息上传风险|随模组与样本更新，周期未知|披露服务端点，不代表公共接口|未确认第三方调用权，不安装或代传|

## 本地战绩核验

- STS1 在 SlayTheSpire/runs 下读取 127 个 .run，play_id 去重后 127。card_choices 有 floor、picked、not_picked，relics_obtained 有 floor、key，另有 boss_relics、master_deck、victory、ascension_level。获得记录不能证明所有被展示遗物。
- STS2 在 %APPDATA%/SlayTheSpire2 下仅统计 history 目录的 81 个 .run，按 seed 与 start_time 初筛 81 组。v0.98.0/1/2/3 分别 2/5/32/23 局，v0.99.1、0.103.2、0.107.1、0.113.1 分别 4/2/12/1 局。map_point_history 内 3702 条 player_stats，1961 条带 card_choices，1177 条带 relic_choices，候选含 was_picked。players 有牌组、遗物。win、was_abandoned 与 ascension 在局级。候选条数不等于决策次数。
- 以上为本地文件计数，未将日志加入归档。还需逐版验证多人、同节点多次奖励、跳过、特殊种子及模组口径。优先使用本地规则和日志做验证，再申请使用外部样本。
