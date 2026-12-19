# EXP-001: Agent architecture ablation

This is a test-only experiment runner. It does not change `AgentService`, tools, the knowledge base, or the dev-v1 questions/rubrics. It does not read rubrics, expected answers, or other experiment groups' responses. The raw output is an independent JSONL under `target/exp001/<run>/raw.jsonl`; it contains prompts, tool returns, and may contain local data, so keep it local.

## Groups

| Group | Input and execution |
|---|---|
| A / `A` | One user message containing only the unchanged original question; no system prompt or tools. |
| B / `B_FULL` | One user message containing the unchanged question and only `EXECUTED` real result strings from the historical Trace. No system prompt or tools. |
| B / `B_FIRST2` | Extra B variant for D01 and D29, restricted to `EXECUTED` results from historical rounds 1–2. |
| C / `C_MINIMAL` | Test-side loop with the same registered tools/data, RepeatGuard behavior, and five tool-round limit. Its reduced system prompt retains factual constraints, version handling, and insufficient-information handling. |
| D / `D_CURRENT` | Current `AgentService` and its full prompt/tool behavior. Each question starts a fresh service call. |

Every model request records its LangChain4j message objects in order, tool specifications, model, temperature, output cap, usage, latency, and errors. The message/specification `toString()` renderings capture the submitted logical content (not a raw HTTP body). The experiment also records actual tool calls/results and both proposed and executed call counts. D's prompt and tool configuration are captured from requests passed to the existing model client, not reconstructed from a copied prompt string.

All groups use the same configured model and temperature 0.2. The test-only model client disables SDK retries (`maxRetries=0`) and applies a 512-token output cap to every request, including D. This is an intentional, recorded deviation from the production client's default retry behavior/output limit; it bounds spend and makes request accounting interpretable. The production constructor retains its existing default retry count and behavior.

## Offline validation (no model calls)

Use the existing live baseline as the source Trace. `plan.py` checks that it is real (not a mock), has the same question snapshot, and contains the six unchanged questions.

```powershell
python -B -X utf8 -m unittest discover -s eval/exp001 -v
python -B -X utf8 eval/exp001/plan.py target/dev-eval/baseline-20261219090204/raw.jsonl
mvn -o "-Dtest=Exp001LiveTests" "-Dexp001.live=false" test
```

The Maven test is disabled unless `-Dexp001.live=true` is explicitly supplied. The preflight uses the historical baseline currently in `target`; if it is absent, provide another compatible live `raw.jsonl`.

## Budget and estimated scale

The historical six-question Current Agent Trace has 22 logical requests and 95,059 recorded input+output tokens (76,410 input; 18,649 output). Its observed input average is about 3,473 tokens/request. These are historical measurements, not predictions for other groups.

| Scenario | Requests | Output-token ceiling |
|---|---:|---:|
| Lean: A/B 14 + C 6 + D historical 22 | 42 | 21,504 |
| Historical-shaped: A/B 14 + C/D 22 each | 58 | 29,696 |
| Hard cap: A/B 14 + C/D up to 36 each | 86 | 44,032 |

Each run also has a strict 86-logical-request cap, 512 requested output tokens per request, 80,000 serialized prompt/tool bytes per request, and 500,000 bytes cumulatively. `plan.py` currently estimates about 107k–214k tokens for the lean scenario and 163k–222k for the historical-shaped scenario; these are exploratory ranges using historical D usage, same-per-request historical input for C, UTF-8 bytes / 4 through bytes for A/B, and the output caps. They are not tokenizer-measured guarantees. The separate byte budget is the hard input-size safety bound; it is not misreported as exact token usage. SDK automatic retries are disabled in this runner. Provider-side accounting can still differ from the request's reported usage.

Use the printed range as planning context, not a price quote. It does not include unrelated database/vector-service costs. Stop and inspect the partial JSONL if the global budget is reached; the runner refuses additional requests rather than silently increasing the cap.

## Explicit live command

Use the historical source trace and the same model/database/policy snapshots for all later repeats. The version labels below are required experiment metadata; use stable identifiers (not secrets), and keep them unchanged for any repeat that is to be compared. Existing Spring/DashScope configuration must already be available to Maven.

```powershell
$run = "exp001-" + (Get-Date -Format yyyyMMddHHmmss)
$trace = "target/dev-eval/baseline-20261219090204/raw.jsonl"
mvn "-Dtest=Exp001LiveTests" "-Dexp001.live=true" `
  "-Dexp001.run=$run" "-Dexp001.trace=$trace" `
  "-Dexp001.databaseVersion=REPLACE_WITH_IMMUTABLE_DB_SNAPSHOT_ID" `
  "-Dexp001.policyVersion=REPLACE_WITH_IMMUTABLE_POLICY_CORPUS_ID" test
$raw = "target/exp001/$run/raw.jsonl"
```

One exploratory run makes 42–86 logical model requests (A=6, B=8, C/D=6–36 each); it is not a confirmation run. Verify the header, six questions, exact original prompts, all variants, usage fields, and end reasons before comparing. Repeat only a consequential difference, with a new run ID and identical model/database/policy labels and settings. There is deliberately no built-in automated rubric grader: judge the saved answers side-by-side without injecting the rubric into any model request. Unverified game mechanics should be labeled `UNKNOWN`.
