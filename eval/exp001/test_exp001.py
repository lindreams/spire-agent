import hashlib
import json
import tempfile
import unittest
from unittest.mock import patch
from pathlib import Path

import plan


class Exp001PreflightTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        questions = Path(directory.name) / "questions.jsonl"
        questions.write_text("".join(
            json.dumps({"key": f"D{i:02}", "turns": [f"fixture {i}"]}) + "\n"
            for i in range(1, 51)
        ), encoding="utf-8")
        override = patch.object(plan, "QUESTIONS", questions)
        override.start()
        self.addCleanup(override.stop)

    def test_only_executed_calls_are_used_and_prefix_is_round_bounded(self):
        row = {"traces": [{"rounds": [
            {"calls": [
                {"status": "EXECUTED", "name": "search_cards", "arguments": "{}", "result": "raw-1"},
                {"status": "REUSED", "name": "search_cards", "arguments": "{}", "result": "cached"},
                {"status": "SKIPPED", "name": "search_cards", "arguments": "{}", "result": None},
            ]},
            {"calls": [{"status": "EXECUTED", "name": "get_card", "arguments": "{}", "result": "raw-2"}]},
            {"calls": [{"status": "EXECUTED", "name": "search_relics", "arguments": "{}", "result": "raw-3"}]},
        ]}]}
        self.assertEqual(["raw-1", "raw-2"], [item["result"] for item in plan.executed_results(row, 2)])
        self.assertEqual(["raw-1", "raw-2", "raw-3"],
                         [item["result"] for item in plan.executed_results(row)])

    def test_historical_trace_must_match_question_snapshot_and_be_live(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "raw.jsonl"
            path.write_text(json.dumps({"format": "wrong"}) + "\n", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "does not match"):
                plan.validate(path)

    def test_mock_trace_cannot_be_used_as_direct_context_source(self):
        digest = hashlib.sha256(plan.QUESTIONS.read_bytes()).hexdigest()
        header = {"format": "spire-dev-1", "questionsSha": digest,
                  "config": {"offline": True}}
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "mock.jsonl"
            path.write_text(json.dumps(header) + "\n", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "real tool-return"):
                plan.validate(path)


if __name__ == "__main__":
    unittest.main()
