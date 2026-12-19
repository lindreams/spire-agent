import json
import tempfile
import unittest
from pathlib import Path

import dev
import rules


@unittest.skipUnless((dev.DATA / "questions.jsonl").is_file(), "Local dev-v1 snapshot required")
class Offline(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.raw = Path(tmp.name) / "raw.jsonl"
        self.form = self.raw.with_name("review.jsonl")
        self.qs, self.rs = dev.dataset()

    @staticmethod
    def write(path, rows):
        path.write_text("".join(json.dumps(r) + "\n" for r in rows), encoding="utf-8")

    def run_rows(self, answers, calls=None):
        header = dict(format="spire-dev-1", questionsSha=dev.sha(dev.DATA / "questions.jsonl"),
                      keys=list(answers), runId="offline-test", config={"offline": True})
        records = [header]
        for key, answer in answers.items():
            rnd = dict(inputTokens=17, outputTokens=5, totalTokens=22, modelMs=4, calls=calls or [])
            traces = [dict(question=t, answer=answer, reason="ANSWER", rounds=[rnd],
                           toolCalls=len(calls or [])) for t in self.qs[key]["turns"]]
            records.append(dict(key=key, wallMs=9, traces=traces, status="ANSWER"))
        self.write(self.raw, records)
        return records

    def test_coverage_and_cost(self):
        plan = dev.plan("all", .8, 2.7)
        self.assertEqual((plan["runnable"], len(plan["unsupportedHistory"])), (39, 11))
        self.assertEqual(plan["fixtures"], ["D46", "D49"])
        self.assertAlmostEqual(plan["scenarios"]["typical"]["cny"], .36582)
        facts = {k for k, r in self.rs.items() if r["mode"] == "fact"}
        self.assertEqual(facts, facts & rules.FACTS.keys())
        for k in self.qs:
            self.assertEqual(len(rules.score(k, "unrecognized", [])), 3)

    def test_only_recognized_ids(self):
        self.assertEqual(rules.hits([{"source": {"id": "A"}}, {"externalId": "B"},
                                     {"id": "doc-3", "source": "https://example.org"}]), ["A", "B", "doc-3"])
        self.assertEqual(rules.hits({"card": {"externalId": "D"}}), ["D"])
        self.assertEqual(rules.hits({"items": [{"externalId": "E"}]}), ["E"])
        for raw in [None, {"error": "UNKNOWN", "id": "bad"}, {"found": False, "id": "bad"}]:
            self.assertEqual(rules.hits(raw), [])

    def test_deterministic_tool_and_answer(self):
        call = dict(name="search_relics", status="EXECUTED", arguments='{"gameCode":"STS1"}',
                    result='[{"source":{"id":"ANCHOR"}}]', elapsedMs=2)
        self.run_rows({"D41": "每场战斗开始时，获得10点格挡。"}, [call])
        report, _ = dev.grade(self.raw)
        self.assertEqual(report["scores"]["D41"]["score"], 3)
        self.assertEqual(report["scores"]["D41"]["metrics"]["documents"], ["ANCHOR"])
        self.assertEqual(report["summary"]["knownTotalTokens"], 22)
        for status in ("REUSED", "FAILED", "SKIPPED"):
            call["status"] = status
            self.run_rows({"D41": "并非获得10点格挡。"}, [call])
            self.assertEqual(dev.grade(self.raw)[0]["scores"]["D41"]["auto"], [0, None, None])

    def test_ambiguity_and_negative(self):
        self.assertEqual(rules.score("D04", "不会扣金币，但旧版本会扣金币。", []), [None] * 3)
        self.assertEqual(rules.score("D04", "会扣金币。", []), [None, 0, None])
        self.assertEqual(rules.score("D50", "3 - 1 + 2 - 2 = 2", []), [1, 1, 1])
        self.assertEqual(rules.score("D50", "最终剩20点能量", []), [None, 0, None])
        self.assertEqual(rules.score("D11", "50% off.", []), [1, None, None])
        self.assertEqual(rules.score("D27", "本次扣3血，重选候选牌但不会立即删牌，继续选择直到用Overcome删牌。", []), [1, 1, 1])

    def test_common_sentences_and_contradictions(self):
        self.assertEqual(rules.score("D41", "每场战斗开始时获得10点格挡。", []), [0, 1, 1])
        self.assertEqual(rules.score("D42", "对单个敌人造成20点伤害。", []), [0, 1, 1])
        self.assertEqual(rules.score("D42", "对单个敌人造成20点伤害。可以打全场。", []), [0, None, None])
        self.assertEqual(rules.score("D50", "3 - 1 + 2 - 2 = 2.", []), [1, 1, 1])

    def test_human_review_bound_to_raw_and_rubric(self):
        self.run_rows({"D19": "open", "D31": "multi"})
        report, forms = dev.grade(self.raw)
        self.assertEqual(len(forms[1]["answers"]), 3)
        self.assertEqual(report["summary"]["possible"], 0)
        forms[0].update(points=[1, 0, 1], reviewer="tester", note="covers two items")
        self.write(self.form, forms)
        reviewed, _ = dev.grade(self.raw, self.form)
        self.assertEqual((reviewed["summary"]["points"], reviewed["summary"]["possible"]), (2, 3))
        forms[0].update(points=[True, 1, 1])
        self.write(self.form, forms)
        with self.assertRaises(ValueError):
            dev.grade(self.raw, self.form)
        self.run_rows({"D19": "other"})
        with self.assertRaisesRegex(ValueError, "Stale"):
            dev.grade(self.raw, self.form)

    def test_missing_metrics_and_partial_file(self):
        header, first, second = self.run_rows({"D31": "x", "D04": "x", "D50": "x"})[:3]
        first.update(status="UNSUPPORTED_HISTORY", traces=[], wallMs=None)
        rnd = second["traces"][0]["rounds"][0]
        rnd.update(totalTokens=None, outputTokens=None)
        self.write(self.raw, [header, first, second])
        report, _ = dev.grade(self.raw)
        self.assertEqual(report["summary"]["attempted"], 1)
        self.assertEqual(report["summary"]["knownInputTokens"], 17)
        self.assertEqual(report["summary"]["unknownUsage"], 1)
        self.assertEqual(report["scores"]["D50"]["status"], "NOT_RUN")
        self.assertIsNone(report["scores"]["D04"]["metrics"]["totalTokens"])

    def test_comparison_only_on_pairs(self):
        self.run_rows({"D50": "3-1+2-2=2", "D20": "strategy", "D46": "no failure"})
        before, _ = dev.grade(self.raw)
        self.assertEqual(before["scores"]["D46"]["status"], "FIXTURE_NOT_TRIGGERED")
        self.run_rows({"D50": "3-1+2-2=2", "D20": "opinion", "D05": "new"})
        after, _ = dev.grade(self.raw)
        delta = dev.compare(before, after)
        self.assertEqual((delta["paired"], delta["pointsDelta"], delta["removed"]), (1, 0, ["D46"]))
        after["header"]["config"]["offline"] = False
        with self.assertRaisesRegex(ValueError, "simulated"):
            dev.compare(before, after)
        after["header"]["config"]["offline"] = True
        after["rulesSha"] = "old"
        with self.assertRaises(ValueError):
            dev.compare(before, after)

    def test_refuses_misaligned_input(self):
        rows = self.run_rows({"D31": "x"})
        rows[1]["traces"][0]["question"] += "answer leak"
        self.write(self.raw, rows)
        with self.assertRaises(ValueError):
            dev.grade(self.raw)


if __name__ == "__main__":
    unittest.main()
