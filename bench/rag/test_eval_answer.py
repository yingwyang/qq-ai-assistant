import unittest
from unittest import mock

import eval_answer


class EvalAnswerTest(unittest.TestCase):
    def test_model_ref_splits_only_first_slash(self):
        self.assertEqual(("opencodego", "deepseek-v4.1-flash"),
                         eval_answer.parse_model_ref("opencodego/deepseek-v4.1-flash"))
        self.assertEqual(("siliconflow", "zai-org/GLM-4.5V"),
                         eval_answer.parse_model_ref("siliconflow/zai-org/GLM-4.5V"))
        with self.assertRaises(ValueError):
            eval_answer.parse_model_ref("default")

    @mock.patch.object(eval_answer, "ENV", {"ASTRBOT_TOKEN": "fixture-token"})
    @mock.patch.object(eval_answer.urllib.request, "urlopen")
    def test_independent_model_refs_are_sent_to_astrbot(self, urlopen):
        response = mock.MagicMock()
        response.__enter__.return_value.read.return_value = (
            'data: {"type":"plain","data":"{\\"score\\": 4}"}\n').encode()
        urlopen.return_value = response
        self.assertEqual(4, eval_answer.judge("q", "gold", "answer",
                                              judge_model="otherprovider/judge-model"))
        request = urlopen.call_args.args[0]
        body = __import__("json").loads(request.data.decode())
        self.assertEqual("otherprovider/judge-model", body["selected_provider"])
        self.assertEqual("judge-model", body["selected_model"])
        self.assertEqual("fixture-token", request.get_header("X-api-key"))

    @mock.patch.object(eval_answer, "kb_context", return_value="evidence")
    @mock.patch.object(eval_answer, "gold_text", return_value="gold")
    @mock.patch.object(eval_answer, "ask_with_context", return_value="answer")
    @mock.patch.object(eval_answer, "judge", return_value=5)
    def test_run_one_carries_models_and_repeat_metadata(self, judge, ask, gold, kb):
        item = {"id": "q001", "type": "fact", "group_id": "g", "question": "q", "gold_message_ids": [1]}
        row = eval_answer.run_one(item, "rag", "http://fixture", "token", run=3,
                                  answer_model="answer/model-a", judge_model="judge/model-j")
        self.assertEqual(3, row["run"])
        self.assertEqual("answer/model-a", row["answer_model"])
        self.assertEqual("judge/model-j", row["judge_model"])
        self.assertEqual(5, row["score"])
        judge.assert_called_once_with("q", "gold", "answer", judge_model="judge/model-j")
        ask.assert_called_once_with("q", "evidence", bounded=True, answer_model="answer/model-a")

    @mock.patch.object(eval_answer, "kb_context", side_effect=RuntimeError("offline"))
    def test_errors_are_explicit_zero_with_model_metadata(self, kb):
        item = {"id": "q1", "type": "fact", "group_id": "g", "question": "q", "gold_message_ids": [1]}
        row = eval_answer.run_one(item, "rag", "http://fixture", "token", run=2)
        self.assertEqual(0, row["score"])
        self.assertEqual(2, row["run"])
        self.assertTrue(row["answer"].startswith("ERROR:"))
        self.assertIn("judge_model", row)

    @mock.patch.object(eval_answer.urllib.request, "urlopen")
    def test_kb_context_requests_neighbors_and_numbers_anchors_before_dedup_neighbors(self, urlopen):
        payload = {
            "data": [
                {"messageId": 1, "sender": "甲", "content": "锚点1",
                 "neighbors": [{"messageId": 2, "sender": "乙", "content": "邻域2"},
                               {"messageId": 3, "sender": "丙", "content": "截断邻域3"}]},
                {"messageId": 3, "sender": "丙", "content": "完整锚点3",
                 "neighbors": [{"messageId": 4, "sender": "丁", "content": "邻域4"}]},
            ]
        }
        response = mock.MagicMock()
        response.__enter__.return_value.read.return_value = __import__("json").dumps(payload).encode()
        urlopen.return_value = response
        with mock.patch.dict("os.environ", QQAI_SELF_QQ="10001"):
            text = eval_answer.kb_context("http://fixture", "token", "g", "q")
        request_url = urlopen.call_args.args[0].full_url
        self.assertIn("neighbors=true", request_url)
        self.assertIn("selfQq=10001", request_url)
        self.assertEqual("[1] 甲: 锚点1\n[2] 丙: 完整锚点3\n[3] 乙: 邻域2\n[4] 丁: 邻域4", text)


if __name__ == "__main__":
    unittest.main()
