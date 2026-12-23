import csv
import json
import os
import tempfile
import unittest
from types import SimpleNamespace
from unittest import mock

import eval_answer
import eval_judge_agreement
import eval_prepare
import eval_review
import eval_stats


class Phase2Test(unittest.TestCase):
    def test_provider_failure_signatures_are_not_answers(self):
        self.assertTrue(eval_answer.is_provider_failure(""))
        self.assertTrue(eval_answer.is_provider_failure("LLM 请求失败：未找到指定的提供商 `x`"))
        self.assertTrue(eval_answer.is_provider_failure("# 特殊情况处理（按优先级从上到下判断）\nA"))
        self.assertFalse(eval_answer.is_provider_failure("4"))
        self.assertFalse(eval_answer.is_provider_failure("群记录里没有相关内容"))

    @mock.patch.object(eval_answer, "astrbot_chat", return_value="LLM 请求失败：未找到指定的提供商 `x`")
    def test_checked_chat_rejects_provider_error(self, chat):
        with self.assertRaises(eval_answer.ProviderReplyError):
            eval_answer.checked_chat("q", model_ref="source/model")

    def test_same_hits_produce_anchor_only_and_dedup_neighborhood_contexts(self):
        hits = [
            {"messageId": 1, "sender": "甲", "content": "锚点1", "neighbors": [{"messageId": 2, "sender": "乙", "content": "邻2"}, {"messageId": 1, "sender": "甲", "content": "重复"}]},
            {"messageId": 3, "sender": "丙", "content": "锚点3", "neighbors": [{"messageId": 4, "sender": "丁", "content": "邻4"}, {"messageId": 2, "sender": "乙", "content": "重复邻"}]},
        ]
        out = eval_prepare.format_contexts(hits)
        self.assertEqual("[1] 甲: 锚点1\n[2] 丙: 锚点3", out["rag_plain"])
        self.assertEqual("[1] 甲: 锚点1\n[2] 丙: 锚点3\n[3] 乙: 邻2\n[4] 丁: 邻4", out["rag"])
        self.assertEqual([1, 3], out["anchor_ids"])
        self.assertEqual([1, 3, 2, 4], out["expanded_ids"])
        rows = eval_prepare.prepare([{"id": "q1", "type": "fact", "group_id": "g", "question": "问", "gold_message_ids": [1]}],
                                    lambda *a: hits, lambda gid, ids: "[1] gold", lambda *a: "当天上下文", 5)
        self.assertEqual(rows[0]["contexts"]["rag"], out["rag"])
        self.assertEqual(eval_answer.sha256_text(out["rag_plain"]), rows[0]["rag_plain_sha256"])

    @mock.patch.object(eval_answer, "ask_with_context", return_value="完整回答" * 80)
    @mock.patch.object(eval_answer, "judge", return_value=5)
    def test_prepared_answer_keeps_full_text_and_binds_context(self, judge, ask):
        item = {"id": "q1", "type": "fact", "question": "问", "gold_text": "参考", "contexts": {"rag_plain": "锚点", "rag": "锚点\n邻域", "full": "全量"}}
        row = eval_answer.run_prepared_one(item, "rag_plain", 2, "a/answer", "j/judge")
        self.assertEqual("ok", row["answer_status"])
        self.assertEqual("ok", row["judge_status"])
        self.assertEqual(320, len(row["answer"]))
        self.assertEqual(eval_answer.sha256_text("锚点"), row["context_sha256"])
        self.assertEqual(eval_answer.sha256_text(row["answer"]), row["answer_sha256"])
        ask.assert_called_once_with("问", "锚点", bounded=True, answer_model="a/answer")
        judge.assert_called_once_with("问", "参考", row["answer"], judge_model="j/judge")

    @mock.patch.object(eval_answer, "ask_with_context", return_value="回答")
    @mock.patch.object(eval_answer, "judge", return_value=0)
    def test_judge_failure_is_distinct_from_legitimate_answer(self, judge, ask):
        item = {"id": "q1", "question": "问", "type": "fact", "gold_text": "g", "contexts": {"rag": "e"}}
        row = eval_answer.run_prepared_one(item, "rag", 1, "a/a", "j/j")
        self.assertEqual(0, row["score"])
        self.assertEqual("ok", row["answer_status"])
        self.assertEqual("judge_error", row["judge_status"])
        self.assertEqual(2, len(row["answer"]))

    @mock.patch.object(eval_answer, "ask_with_context", side_effect=eval_answer.ProviderReplyError("bad upstream"))
    def test_answer_failure_has_zero_and_explicit_type(self, ask):
        item = {"id": "q1", "question": "问", "type": "fact", "gold_text": "g", "contexts": {"rag": "e"}}
        row = eval_answer.run_prepared_one(item, "rag", 1, "a/a", "j/j", attempts=1)
        self.assertEqual(0, row["score"])
        self.assertEqual("answer_error", row["answer_status"])
        self.assertEqual("answer:ProviderReplyError", row["error_type"])
        self.assertEqual("not_run", row["judge_status"])

    def test_checkpoint_resume_retries_failed_key_and_does_not_duplicate_ok(self):
        with tempfile.TemporaryDirectory() as tmp:
            prepared_path = os.path.join(tmp, "contexts.jsonl")
            item = {"id": "q1", "question": "问", "type": "fact", "gold_text": "g", "contexts": {"rag": "e"}}
            with open(prepared_path, "w", encoding="utf-8") as f:
                f.write(json.dumps(item, ensure_ascii=False) + "\n")
            args = SimpleNamespace(run_dir=tmp, checkpoint="", out=os.path.join(tmp, "primary.csv"), resume=False, repeats=1, workers=1,
                                   answer_model="a/a", judge_model="j/j", max_attempts=1)
            with mock.patch.object(eval_answer, "run_prepared_one") as run:
                run.side_effect = lambda it, mode, r, *a: {"id": "q1", "type": "fact", "mode": mode, "run": r, "score": 4,
                    "answer": "a", "answer_chars": 1, "answer_sha256": "h", "context_sha256": "c", "answer_status": "ok",
                    "judge_status": "ok", "error_type": "", "answer_latency_ms": 1, "judge_latency_ms": 1,
                    "answer_model": "a/a", "judge_model": "j/j"}
                eval_answer.run_prepared_main(args, [item], {"q1": item}, ["rag"])
                self.assertEqual(1, run.call_count)
                args.resume = True
                eval_answer.run_prepared_main(args, [item], {"q1": item}, ["rag"])
                self.assertEqual(1, run.call_count, "成功键续跑不再调用模型")
                args.judge_model = "j/different-judge"
                eval_answer.run_prepared_main(args, [item], {"q1": item}, ["rag"])
                self.assertEqual(2, run.call_count, "换裁判续跑不能复用另一裁判的评分")
            with open(args.out, encoding="utf-8-sig", newline="") as f:
                rows = list(csv.DictReader(f))
            self.assertEqual(1, len(rows))

    def test_repeat_dispersion_and_weighted_kappa(self):
        rows = []
        for run, score in [(1, 5), (2, 1)]:
            rows.append({"id": "q1", "type": "fact", "mode": "rag", "run": run, "score": score})
        result = eval_stats.analyze(rows, resamples=100, permutations=100)
        rep = result["modes"]["rag"]["repeatability"]
        self.assertEqual(2.0, rep["meanWithinQuestionStd"])
        self.assertEqual(4, rep["maxWithinQuestionRange"])
        self.assertEqual(1, rep["questionsWithRangeGte2"])
        self.assertEqual(1.0, eval_judge_agreement.weighted_kappa([1, 2, 3, 4, 5], [1, 2, 3, 4, 5]))
        self.assertLess(eval_judge_agreement.weighted_kappa([1, 2, 3, 4, 5], [5, 4, 3, 2, 1]), 0)
        left = {("q1", "rag", 1): 3, ("q2", "rag", 1): 0}
        right = {("q1", "rag", 1): 5, ("q2", "rag", 1): 1}
        c = eval_judge_agreement.compare_pairs(left, right, resamples=100)
        self.assertEqual(1, c["validPairs"])
        self.assertEqual(2, c["rightMinusLeftMean"])
        self.assertEqual(1, c["invalidLeft"])

    def test_review_blind_sheet_hides_mode_and_merge_reports_pending_or_scored(self):
        prepared = {}
        rows = []
        for i in range(1, 13):
            score = 1 if i <= 3 else (3 if i <= 6 else 5)
            mode = ["none", "full", "rag"][i % 3]
            rows.append({"id": f"q{i}", "type": "fact", "mode": mode, "run": 1, "score": score, "answer": f"answer{i}",
                         "answer_status": "ok", "judge_model": "judge", "answer_sha256": f"h{i}"})
            prepared[f"q{i}"] = {"question": f"question{i}", "gold_text": "g"}
        with tempfile.TemporaryDirectory() as tmp:
            blind, key = os.path.join(tmp, "blind.csv"), os.path.join(tmp, "key.json")
            mapping = eval_review.write_sheet(rows, prepared, blind, key, seed=7, per_band=2)
            self.assertEqual(6, len(mapping))
            with open(blind, encoding="utf-8-sig", newline="") as f:
                exported = list(csv.DictReader(f))
            self.assertNotIn("mode", exported[0])
            self.assertNotIn("score", exported[0])
            self.assertEqual("", exported[0]["human_score_1_to_5"])
            pending = eval_review.merge(blind, key)
            self.assertEqual("pending_human", pending["status"])
            exported[0]["human_score_1_to_5"] = "4"
            exported[0]["critical_error"] = "false"
            with open(blind, "w", encoding="utf-8-sig", newline="") as f:
                w = csv.DictWriter(f, fieldnames=list(exported[0]))
                w.writeheader(); w.writerows(exported)
            partial = eval_review.merge(blind, key)
            self.assertEqual("partial", partial["status"])
            self.assertEqual(1, partial["completed"])


if __name__ == "__main__":
    unittest.main()
