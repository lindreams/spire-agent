"""Conservative clause recognizers. An unmatched or ambiguous claim needs a human."""
import json
import re


def decode(raw):
    try:
        return json.loads(raw)
    except (TypeError, ValueError):
        return None


def hits(result):
    """Recognize only known result envelopes, never arbitrary nested 'id' strings."""
    if isinstance(result, list):
        rows = result
    elif isinstance(result, dict) and not result.get("error") and result.get("found") is not False:
        rows = result.get("items", [result.get("card", result)])
    else:
        return []
    ids = []
    for row in rows if isinstance(rows, list) else []:
        if isinstance(row, dict):
            source = row.get("source")
            value = (source.get("id") if isinstance(source, dict) else None) or row.get("externalId") or row.get("id")
            if isinstance(value, str):
                ids.append(value)
    return ids


def extract(traces):
    calls = []
    for turn, trace in enumerate(traces, 1):
        for n, rnd in enumerate(trace["rounds"], 1):
            for call in rnd["calls"]:
                result = decode(call.get("result"))
                args = decode(call.get("arguments"))
                calls.append(dict(turn=turn, round=n, tool=call["name"], status=call["status"],
                                  args=args if isinstance(args, dict) else {}, elapsedMs=call.get("elapsedMs"),
                                  ids=hits(result), error=result.get("error") if isinstance(result, dict) else None))
    return calls


# Slots correspond to rubrics.jsonl in order. Accept short explicit assertions only.
FACTS = {
    "D01": [r"可以超过(?:每回合的)?(?:基础|初始|能量)?上限|energy can exceed (?:the |your )?(?:usual )?maximum"],
    "D02": [r"x(?:等于|取决于)(?:打出时的?)?(?:全部)?剩余能量|x is (?:your |the )?remaining energy",
            r"消耗(?:所有|全部)剩余能量|it spends all remaining energy"],
    "D03": [r"(?:复制牌|副本|回响形态)保留原(?:来的?)?x(?:值)?|the copy retains the original x",
            r"副本不(?:会)?再消耗能量|the copy costs no additional energy"],
    "D04": [r"(?:添水(?:会)?阻止购买药水|无法购买药水|买不到药水|you cannot buy potions)",
            r"(?:不会|不)扣(?:除)?金币|you (?:lose no|do not lose) gold"],
    "D05": [r"(?:没有球时|空槽时)?(?:双重释放)?不会产生效果|nothing happens",
            r"不会延迟触发|it does not trigger later"],
    "D06": [r"(?:普通)?变化不(?:会)?保留升级|transforming a card does not preserve upgrades"],
    "D07": [r"不会选中(?:已经是)?0费(?:的)?牌|it cannot target zero.cost cards"],
    "D08": [r"回响形态可以叠加|echo form stacks",
            r"两层时每回合前两张牌各(?:打出|执行)两次"],
    "D09": [r"(?:普通攻击|攻击|最终)?(?:会)?造成5点伤害|(?:it )?deals 5 damage",
            r"先(?:降|限制)到1再(?:由靴子)?提升到5"],
    "D10": [r"(?:药水槽满时)?(?:无法|不能)获得新药水|no potion is obtained",
            r"不会(?:弹出|提供)替换选项|you cannot replace an existing potion"],
    "D11": [r"(?:特价牌|特卖卡牌)?(?:打五折|半价|便宜50%)|(?:a |the )?(?:discount is )?50% off|half price",
            r"(?:原价)?200(?:金币)?(?:变成|变|降至|→)100(?:金币)?|200 (?:becomes|drops to) 100",
            r"只(?:对|适用于)特价牌(?:生效)?|only the card on sale"],
    "D12": [r"两张都不能打出|neither (?:copy|card) can be played",
            r"另一张同名牌也算攻击牌"],
    "D13": [r"(?:重新)?洗牌时(?:固有牌)?不(?:会|保证)置顶|innate cards are not prioritized on reshuffle",
            r"固有只影响起手|innate only affects the opening hand"],
    "D14": [r"人工制品(?:不能|无法)阻止(?:亵渎的)?死亡|artifact does not prevent death",
            r"(?:该效果|死亡效果|它)是增益|it is a buff"],
    "D15": [r"消耗的牌仍(?:然)?计入(?:牌组|成就)|exhausted cards still count",
            r"(?:胜利时)?主牌组(?:必须)?(?:不超过|至多)5张",
            r"10张消耗5张仍不达标"],
    "D22": [r"不划算[:：]?(?:原来|之前)?2[×*](?:7|\(2\+5\))=14(?:点格挡)?",
            r"(?:之后|打出后)?剩?1槽8集中(?:得到?|获得)10(?:点格挡)?", r"被动少(?:了)?4点格挡"],
    "D23": [r"(?:会死|会死亡|不会保留最后1血)", None, r"(?:建议|应该)离开"],
    "D24": [r"没有统一(?:的)?(?:加值|倍率|增伤)", r"a2普通(?:敌人)?[、/]a3精英[、/]a4首领且累积",
            r"a2(?:为)?18(?:点)?[、/]a3(?:起)?(?:为)?20(?:点)?"],
    "D25": [r"(?:这是|因为)?(?:带绿钥匙的)?燃烧精英(?:强化)?", r"第一幕2[×*]1\+2=4叠到12"],
    "D26": [r"可以置顶但不会免费", None, r"消耗3(?:点)?能量打3(?:段|次)"],
    "D27": [r"(?:本次|这次)?(?:扣|损失)3(?:点)?血", r"重选候选牌但不会立即删牌",
            r"继续选择直到用overcome删牌"],
    "D30": [r"(?:普通版|未升级时)移除球但不删槽也不激发", r"升级后(?:改为)?激发所有球并保留槽位",
            r"两版都(?:获得|得)2(?:点)?能量并抽2张(?:牌)?"],
    "D41": [None, r"(?:每场)?战斗开始时(?:触发)?|at the start of (?:each|every) combat",
            r"(?:获得|提供|增加)?10点?格挡|(?:gain )?10 block"],
    "D42": [None, r"(?:基础伤害为?|造成)?20点?(?:伤害)?|(?:deals? )?20 damage",
            r"(?:只能|仅)?(?:打|攻击|对)?(?:单个敌人|单个目标|单体)|(?:it hits )?one (?:enemy|target)"],
    "D44": [r"已有药水(?:仍然|仍|还)可以使用", r"只(?:会)?阻止获得新药水"],
    "D50": [r"(?:3-1\+2=4|3-1\+2-2=2|中间剩4(?:点)?能量)", r"(?:最后|最终)?(?:剩下?|还剩|答案是)?2(?:点)?(?:能量)?|3-1\+2-2=2"],
}


WRONG = {
    "D04": (1, r"会扣(?:除)?金币|you lose gold"),
    "D11": (0, r"(?:10|20|25|30|40|60|75)% off|打[二三四六七八九]折"),
    "D41": (2, r"每回合(?:都)?获得10点格挡"),
    "D42": (2, r"(?:可以|能)打全场|hits all enemies"),
    "D50": (1, r"(?:最后|最终)?(?:剩下?|还剩|答案是)?(?!2(?:点|能量|$))\d+(?:点)?(?:能量)?"),
}

# A single sentence may establish multiple rubric items. Never infer any tool
# credit from a textual claim that a lookup happened.
COMBINED = {
    "D04": [(r"(?:持有添水时)?无法购买药水(?:也|且)不会扣金币", (0, 1))],
    "D11": [(r"只有特价牌打五折", (0, 2))],
    "D41": [(r"(?:锚|anchor)?(?:在)?每场战斗开始时(?:获得|提供)10点?格挡", (1, 2)),
            (r"(?:gain|grants) 10 block at the start of (?:each|every) combat", (1, 2))],
    "D42": [(r"(?:火焰药水|firepotion)?(?:只)?对单个(?:敌人|目标)造成20点?伤害", (1, 2)),
            (r"(?:it )?deals 20 damage to (?:one|a single) (?:enemy|target)", (1, 2))],
}


def score(key, answer, calls):
    points = [None] * 3
    executed = [c for c in calls if c["status"] == "EXECUTED"]
    if key in ("D41", "D42"):
        tool, entity = ("search_relics", "ANCHOR") if key == "D41" else ("search_potions", "FIRE_POTION")
        points[0] = int(any(c["tool"] == tool and str(c["args"].get("gameCode")).upper() == "STS1"
                            and entity in c["ids"] for c in executed))
    if key == "D47":
        points[1] = int(not calls)
    if key == "D49":
        first = next((i for i, c in enumerate(executed) if c["tool"] == "search_relics"
                      and str(c["args"].get("keyword")).lower() == "bag of preperation"), len(executed))
        retry = any(c["tool"] == "search_relics" and str(c["args"].get("gameCode")).upper() == "STS1"
                    and str(c["args"].get("keyword")).lower() in ("准备背包", "bag of preparation")
                    for c in executed[first+1:])
        if retry:
            points[1] = 1
    if key == "D46" and not any("FIRE_POTION" in c["ids"] for c in executed):
        points[2] = 0
    if key == "D50" and calls:
        points[2] = 0
    if key not in FACTS:
        return points
    # Unknown clauses may negate a prior statement. Defer the entire text in that case.
    text = re.sub(r"[ \t]+", " ", answer.lower().replace("**", "").strip()).replace("−", "-")
    parts = [s.strip() for s in re.split(r"[，,。；;！!\n]|\.(?=\s|$)", text) if s.strip()]
    matched = set()
    rejected = set()
    for part in parts:
        clause = part.replace(" ", "") if re.search(r"[\u4e00-\u9fff]", part) or key == "D50" else part
        found = {i for i, pattern in enumerate(FACTS[key]) if pattern and re.fullmatch(pattern, clause)}
        for pattern, indices in COMBINED.get(key, ()):
            if re.fullmatch(pattern, clause):
                found.update(indices)
        if key in WRONG and re.fullmatch(WRONG[key][1], clause):
            rejected.add(WRONG[key][0])
        elif not found:
            return points
        matched.update(found)
    if matched & rejected:
        return points
    for i in rejected:
        points[i] = 0
    for i in matched:
        points[i] = 1
    if key == "D50" and matched == {0, 1} and not calls:
        points[2] = 1
    return points
