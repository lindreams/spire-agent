"""Offline EXP-001 preflight and historical-trace validation."""
import argparse
import hashlib
import json
from pathlib import Path

KEYS = ("D01", "D04", "D19", "D29", "D41", "D43")
MAX_REQUESTS = 86
MAX_OUTPUT_TOKENS = 512
MAX_INPUT_BYTES = 500_000
QUESTIONS = Path("eval/dev-v1/questions.jsonl")


def read_jsonl(path):
    return [json.loads(line) for line in Path(path).read_text(encoding="utf-8").splitlines()]


def validate(trace_path):
    data = read_jsonl(QUESTIONS)
    questions = {row["key"]: row for row in data}
    if len(questions) != 50:
        raise ValueError("Expected the unchanged 50-question dev-v1 snapshot")
    header, *records = read_jsonl(trace_path)
    digest = hashlib.sha256(QUESTIONS.read_bytes()).hexdigest()
    if header.get("format") != "spire-dev-1" or header.get("questionsSha") != digest:
        raise ValueError("Historical trace does not match the current question snapshot")
    if header.get("config", {}).get("offline") is not False:
        raise ValueError("EXP-001 requires real tool-return data in the historical trace")
    rows = {row["key"]: row for row in records}
    if len(rows) != len(records):
        raise ValueError("Duplicate key in historical trace")
    missing = set(KEYS) - rows.keys()
    if missing:
        raise ValueError("Historical trace is missing: " + ", ".join(sorted(missing)))
    for key in KEYS:
        traces = rows[key].get("traces", [])
        if not traces or traces[0].get("question") != questions[key]["turns"][0]:
            raise ValueError("Original question mismatch for " + key)
    return header, rows


def executed_results(row, round_limit=None):
    traces = row["traces"]
    if len(traces) != 1:
        raise ValueError("Expected one independent historical trace per question")
    rounds = traces[0].get("rounds", [])
    if round_limit is not None:
        rounds = rounds[:round_limit]
    results = []
    for round_index, turn in enumerate(rounds, 1):
        for call in turn.get("calls", []):
            if call.get("status") == "EXECUTED" and isinstance(call.get("result"), str):
                results.append({
                    "round": round_index,
                    "tool": call.get("name"),
                    "arguments": call.get("arguments"),
                    "result": call["result"],
                })
    return results


def preflight(trace_path):
    header, rows = validate(trace_path)
    historical = {}
    evidence_bytes = {}
    question_rows = {row["key"]: row for row in read_jsonl(QUESTIONS)}
    direct_prompt_bytes = {"A": 0, "B_full": 0, "B_first2_extra": 0}
    for key in KEYS:
        trace = rows[key]["traces"][0]
        rounds = trace.get("rounds", [])
        question = question_rows[key]["turns"][0]
        evidence = executed_results(rows[key])
        first_two = executed_results(rows[key], 2)
        historical[key] = {
            "status": rows[key].get("status"),
            "requests": len(rounds),
            "inputTokens": sum((r.get("inputTokens") or 0) for r in rounds),
            "outputTokens": sum((r.get("outputTokens") or 0) for r in rounds),
        }
        evidence_bytes[key] = len(json.dumps(evidence, ensure_ascii=False).encode("utf-8"))
        direct_prompt_bytes["A"] += len(question.encode("utf-8"))
        instruction = "\n\n请依据下列数据回答；若数据不足以支持结论，请明确说明信息不足，不要假设未提供的事实。\n" \
                      "已执行工具的真实返回数据（原样）：\n"
        direct_prompt_bytes["B_full"] += len(
            (question + instruction + json.dumps(evidence, ensure_ascii=False)).encode("utf-8"))
        if key in {"D01", "D29"}:
            direct_prompt_bytes["B_first2_extra"] += len(
                (question + instruction + json.dumps(first_two, ensure_ascii=False)).encode("utf-8"))
    current_requests = sum(item["requests"] for item in historical.values())
    historical_input = sum(item["inputTokens"] for item in historical.values())
    historical_output = sum(item["outputTokens"] for item in historical.values())
    direct_bytes = sum(direct_prompt_bytes.values())
    direct_token_range = [direct_bytes // 4, direct_bytes]
    historical_average_input = historical_input / max(current_requests, 1)
    estimated_tokens = {}
    for label, minimal_requests in (("lean", 42), ("historical-shaped", 14 + 2 * current_requests)):
        requests = min(minimal_requests, MAX_REQUESTS)
        minimal_agent_requests = max(6, requests - 14 - current_requests)
        minimal_input = round(historical_average_input * minimal_agent_requests)
        max_minimal_input = round(historical_average_input * current_requests)
        input_range = [
            historical_input + minimal_input + direct_token_range[0],
            historical_input + max_minimal_input + direct_token_range[1],
        ]
        estimated_tokens[label] = {
            "inputTokenEstimate": input_range,
            "outputTokenRange": [0, requests * MAX_OUTPUT_TOKENS],
            "totalTokenEstimate": [input_range[0], input_range[1] + requests * MAX_OUTPUT_TOKENS],
            "assumption": "C input approximates historical D tokens/request; A/B use UTF-8 bytes / 4 to bytes.",
        }
    scenarios = {}
    for label, minimal_requests in (("lean", 42), ("historical-shaped", 14 + 2 * current_requests),
                                    ("hard-cap", MAX_REQUESTS)):
        requests = min(minimal_requests, MAX_REQUESTS)
        scenarios[label] = {
            "requests": requests,
            "outputTokenCeiling": requests * MAX_OUTPUT_TOKENS,
            "serializedInputByteCeiling": MAX_INPUT_BYTES,
            "inputBytesPlusOutputTokenCeiling": MAX_INPUT_BYTES + requests * MAX_OUTPUT_TOKENS,
        }
    return {
        "historicalRun": header.get("runId"),
        "historicalModel": header.get("config", {}).get("model"),
        "historicalProfile": header.get("config", {}).get("profile"),
        "keys": list(KEYS),
        "plannedVariants": {"A": 6, "B_full": 6, "B_first2_extra": 2, "C": 6, "D": 6},
        "historicalCurrentAgentRequests": current_requests,
        "historicalCurrentAgentTokens": historical_input + historical_output,
        "historicalByQuestion": historical,
        "directContextEvidenceUtf8Bytes": evidence_bytes,
        "plannedDirectPromptUtf8Bytes": direct_prompt_bytes,
        "exploratoryTokenEstimate": estimated_tokens,
        "safetyBudget": {
            "maxRequests": MAX_REQUESTS,
            "maxOutputTokensPerRequest": MAX_OUTPUT_TOKENS,
            "maxSerializedInputBytes": MAX_INPUT_BYTES,
            "note": "Input byte ceiling is a conservative proxy, not tokenizer-measured tokens.",
        },
        "tokenCeilingScenarios": scenarios,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("trace", type=Path)
    args = parser.parse_args()
    print(json.dumps(preflight(args.trace), ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
