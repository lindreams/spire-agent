"""Offline planner, rubric scorer, human review and paired comparisons for dev-v1."""
import argparse
import hashlib
import json
import math
from collections import Counter
from pathlib import Path

import rules

HERE = Path(__file__).resolve().parent
DATA = HERE.parent / "dev-v1"
SMOKE = "D01,D04,D19,D27,D41,D42,D43,D47,D50,D45"


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def lines(path):
    return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()]


def index(rows):
    keyed = {r["key"]: r for r in rows}
    if len(keyed) != len(rows):
        raise ValueError("Duplicate key")
    return keyed


def dataset():
    qs, rs = [index(lines(DATA / (name + ".jsonl"))) for name in ("questions", "rubrics")]
    if qs.keys() != rs.keys() or set(qs) != {f"D{i:02}" for i in range(1, 51)}:
        raise ValueError("Inconsistent dev-v1 keys")
    for k, r in rs.items():
        if len(r["criteria"]) != 3 or r["status"] not in {"reviewed", "pending_review"}:
            raise ValueError(k)
    return qs, rs


def plan(selection, input_rate, output_rate):
    qs, rs = dataset()
    keys = list(qs) if selection == "all" else selection.split(",")
    if len(keys) != len(set(keys)) or set(keys) - qs.keys():
        raise ValueError("Invalid selection")
    history = [k for k in keys if len(qs[k]["turns"]) > 1]
    fixtures = [k for k in keys if "fixture" in qs[k]]
    n = len(keys) - len(history)
    scenarios = {}
    for label, rounds, prompt, completion in [
        ("short", 1, 2000, 400), ("typical", 2, 3500, 700), ("heavy", 6, 8000, 1500)
    ]:
        count = n * rounds
        scenarios[label] = dict(requests=count, inputTokens=count * prompt, outputTokens=count * completion,
                                cny=round(count * (prompt * input_rate + completion * output_rate) / 1e6, 6))
    return dict(keys=keys, unsupportedHistory=history, fixtures=fixtures, runnable=n,
                pendingReview=[k for k in keys if rs[k]["status"] != "reviewed"],
                ratesPerMillion=[input_rate, output_rate], scenarios=scenarios)


def metrics(row):
    traces = row["traces"]
    rounds = [r for t in traces for r in t["rounds"]]
    calls = rules.extract(traces)
    missing = row["status"] == "ERROR" and (not traces or traces[-1]["reason"] != "ERROR")
    usage = {}
    for key in ("inputTokens", "outputTokens", "totalTokens"):
        values = [r.get(key) for r in rounds]
        usage[key] = sum(values) if values and None not in values and not missing else None
        usage["known" + key[0].upper() + key[1:]] = sum(v for v in values if v is not None)
    return dict(**usage, modelRequests=len(rounds), modelMs=sum(r["modelMs"] for r in rounds),
                wallMs=row.get("wallMs"), calls=calls, traceIncomplete=missing,
                toolCalls=sum(t["toolCalls"] for t in traces),
                strategyCalls=sum(c["status"] == "EXECUTED" and c["tool"] == "search_strategy" for c in calls),
                toolErrors=sum(c["error"] is not None or c["status"] == "FAILED" for c in calls),
                documents=[i for c in calls if c["status"] == "EXECUTED" for i in c["ids"]])


def summarize(rows):
    attempted = [r for r in rows if r["metrics"]["wallMs"] is not None]
    times = sorted(r["metrics"]["wallMs"] for r in attempted)
    complete = [r for r in rows if r["score"] is not None]
    sums = {field: sum(r["metrics"][field] for r in attempted) for field in
            ("knownInputTokens", "knownOutputTokens", "knownTotalTokens", "modelRequests", "toolCalls",
             "strategyCalls", "toolErrors")}
    return dict(selected=len(rows), attempted=len(attempted), status=Counter(r["status"] for r in rows),
                answered=sum(r["execution"] == "ANSWER" for r in rows),
                scored=len(complete), points=sum(r["score"] for r in complete), possible=3 * len(complete),
                decidedCriteria=sum(p is not None for r in rows for p in r.get("points", [])),
                unknownUsage=sum(r["metrics"]["totalTokens"] is None for r in attempted),
                incompleteTraces=sum(r["metrics"]["traceIncomplete"] for r in attempted),
                avgMs=sum(times) / len(times) if times else None,
                p95Ms=times[math.ceil(.95 * len(times))-1] if times else None, **sums)


def grade(raw, review=None):
    qs, rs = dataset()
    header, *records = lines(raw)
    if header["format"] != "spire-dev-1" or header["questionsSha"] != sha(DATA / "questions.jsonl"):
        raise ValueError("Different question snapshot")
    keys = header["keys"]
    if not keys or len(keys) != len(set(keys)) or set(keys) - qs.keys() or [r["key"] for r in records] != keys[:len(records)]:
        raise ValueError("Unexpected run order or key")
    reviews = index(lines(review)) if review else {}
    results, pending = {}, []
    stamp = dict(runId=header["runId"], rawSha=sha(raw), rubricSha=sha(DATA / "rubrics.jsonl"),
                 rulesSha=sha(HERE / "rules.py"), graderSha=sha(HERE / "dev.py"))
    by_key = index(records)
    for k in keys:
        q, rubric = qs[k], rs[k]
        row = by_key.get(k, dict(status="NOT_RUN", traces=[]))
        traces = row["traces"]
        status = row["status"]
        if [t["question"] for t in traces] != q["turns"][:len(traces)]:
            raise ValueError("Mismatched user input " + k)
        m = metrics(row)
        answers = [t.get("answer") for t in traces]
        item = results[k] = dict(execution=status, status=status, metrics=m, answers=answers,
                                 kind=q["kind"], group=q["group"], score=None, error=row.get("error"),
                                 injections=row.get("injections", 0))
        if status != "ANSWER":
            continue
        if len(traces) != len(q["turns"]) or any(t["reason"] != "ANSWER" for t in traces):
            raise ValueError("Incomplete answer " + k)
        if not all(isinstance(a, str) and a.strip() for a in answers):
            item["status"] = "EMPTY_ANSWER"
            continue
        if "fixture" in q and not item["injections"]:
            item["status"] = "FIXTURE_NOT_TRIGGERED"
            continue
        if rubric["status"] != "reviewed":
            item["status"] = "PENDING_RUBRIC"
            continue
        if any(not t["rounds"] for t in traces):
            item["status"] = "MISSING_TRACE"
            continue
        auto = rules.score(k, answers[-1], m["calls"])
        item["auto"] = auto
        item["points"] = auto
        if k in reviews:
            form = reviews.pop(k)
            if any(form.get(f) != v for f, v in stamp.items()):
                raise ValueError("Stale review " + k)
            pts = form["points"]
            if not isinstance(pts, list) or len(pts) != 3 or any(
                    p is not None and (type(p) is not int or p not in (0, 1)) for p in pts):
                raise ValueError("Expected three 0/1/null marks " + k)
            if pts != auto:
                if not form.get("reviewer", "").strip() or not form.get("note", "").strip():
                    raise ValueError("Review requires reviewer and note " + k)
                item.update(points=pts, reviewer=form["reviewer"], note=form["note"])
        if None in item["points"]:
            item["status"] = "NEEDS_REVIEW"
        else:
            item["score"] = sum(item["points"])
            item["status"] = "REVIEWED" if "reviewer" in item else "AUTO"
        pending.append(dict(**stamp, key=k, turns=q["turns"], answers=answers, calls=m["calls"],
                            criteria=rubric["criteria"], evidence=rubric["evidence"], auto=auto,
                            points=item["points"], reviewer=item.get("reviewer", ""), note=item.get("note", "")))
    if reviews:
        raise ValueError("Invalid review keys " + str(list(reviews)))
    rows = list(results.values())
    return dict(header=header, **stamp, summary=summarize(rows), scores=results,
                byMode={mode: summarize([r for k, r in results.items() if rs[k]["mode"] == mode])
                        for mode in sorted({rs[k]["mode"] for k in results})},
                byKind={kind: summarize([r for r in rows if r["kind"] == kind])
                        for kind in sorted({r["kind"] for r in rows})}), pending


def compare(old, new):
    if old["header"]["config"].get("offline") != new["header"]["config"].get("offline"):
        raise ValueError("Cannot compare simulated and live runs")
    if any(old[f] != new[f] for f in ("rubricSha", "rulesSha", "graderSha")) or (
            old["header"]["questionsSha"] != new["header"]["questionsSha"]):
        raise ValueError("Regrade both runs on identical questions, rubrics and rules")
    a, b = old["scores"], new["scores"]
    pairs = {}
    for k in sorted(a.keys() & b.keys()):
        x, y = a[k], b[k]
        change = dict(before=x["status"], after=y["status"], delta=None)
        if x["score"] is not None and y["score"] is not None:
            change["delta"] = y["score"] - x["score"]
        for field in ("wallMs", "totalTokens", "toolCalls"):
            v, w = x["metrics"][field], y["metrics"][field]
            if v is not None and w is not None and all(z["metrics"]["wallMs"] is not None for z in (x, y)):
                change[field + "Delta"] = w - v
        change["documentsChanged"] = x["metrics"]["documents"] != y["metrics"]["documents"]
        pairs[k] = change
    deltas = [p["delta"] for p in pairs.values() if p["delta"] is not None]
    return dict(before=old["header"], after=new["header"], beforeSummary=old["summary"],
                afterSummary=new["summary"], paired=len(deltas),
                improved=[k for k, p in pairs.items() if (p["delta"] or 0) > 0],
                regressed=[k for k, p in pairs.items() if (p["delta"] or 0) < 0],
                pointsDelta=sum(deltas) if deltas else None, possible=3 * len(deltas),
                added=sorted(b.keys() - a.keys()), removed=sorted(a.keys() - b.keys()), changes=pairs)


def dump(value):
    return json.dumps(value, ensure_ascii=False, indent=2)


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    sub = cli.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("plan")
    p.add_argument("--keys", default="all")
    p.add_argument("--input-rate", type=float, default=.8)
    p.add_argument("--output-rate", type=float, default=2.7)
    g = sub.add_parser("grade")
    g.add_argument("raw", type=Path)
    g.add_argument("--review", type=Path)
    g.add_argument("--out", type=Path, required=True)
    c = sub.add_parser("compare")
    c.add_argument("before", type=Path)
    c.add_argument("after", type=Path)
    args = cli.parse_args()
    if args.cmd == "plan":
        print(dump(plan(SMOKE if args.keys == "smoke" else args.keys, args.input_rate, args.output_rate)))
    elif args.cmd == "grade":
        result, forms = grade(args.raw, args.review)
        args.out.mkdir(parents=True, exist_ok=False)
        (args.out / "report.json").write_text(dump(result) + "\n", encoding="utf-8")
        (args.out / "review.jsonl").write_text("".join(json.dumps(f, ensure_ascii=False) + "\n"
                                                        for f in forms), encoding="utf-8")
        print(dump(result["summary"]))
    else:
        print(dump(compare(*(json.loads(p.read_text(encoding="utf-8")) for p in (args.before, args.after)))))


if __name__ == "__main__":
    main()
