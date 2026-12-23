import os
import unittest
from unittest import mock
from urllib.parse import parse_qs, urlsplit

import bench_latency
import eval as retrieval
import eval_answer
import eval_neighbors
import eval_prepare
import eval_scope


class EvalScopeTest(unittest.TestCase):
    @mock.patch.dict(os.environ, QQAI_SELF_QQ="")
    def test_missing_account_rejected_before_local_or_http_request(self):
        with mock.patch("urllib.request.urlopen") as http, mock.patch.object(eval_answer, "mysql") as mysql:
            with self.assertRaises(ValueError):
                retrieval.search("http://fixture", "token", "g", "q", 5)
            with self.assertRaises(ValueError):
                eval_answer.gold_text("g", [1])
            http.assert_not_called()
            mysql.assert_not_called()

    @mock.patch.dict(os.environ, QQAI_SELF_QQ=" official ")
    def test_every_live_request_uses_the_selected_receiver(self):
        with mock.patch("urllib.request.urlopen") as http:
            http.return_value.__enter__.return_value.read.return_value = b'{"code":200,"data":[]}'
            for fn in (retrieval.search, eval_prepare.search, eval_neighbors.search,
                       bench_latency.search, eval_answer.kb_context):
                fn("http://fixture", "token", "g", "q", 5)
                params = parse_qs(urlsplit(http.call_args.args[0].full_url).query)
                self.assertEqual(["official"], params["selfQq"])
                self.assertEqual(["g"], params["groupId"])
            self.assertEqual(5, http.call_count)

    @mock.patch.dict(os.environ, QQAI_SELF_QQ="10001")
    def test_reference_and_day_baseline_have_same_visibility(self):
        visible = eval_scope.visible_messages("g")
        self.assertIn("self_qq=", visible)
        self.assertIn("group_id=", visible)
        self.assertIn("deleted=0 AND recalled=0 AND archived=0", visible)
        with mock.patch.object(eval_answer, "mysql", side_effect=["1\tgold", "2026-12-20", "full", ""]) as db:
            self.assertEqual("[1] gold", eval_answer.gold_text("g", [1]))
            self.assertEqual("full", eval_answer.full_context("g", [1]))
            with self.assertRaises(ValueError):
                eval_answer.gold_text("g", [2])
            for call in db.call_args_list:
                self.assertIn(visible, call.args[0])
