#!/usr/bin/env python3

import json
import os
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest import mock

import kb_backfill


class BackfillHelperTests(unittest.TestCase):
    def test_load_groups_deduplicates_and_ignores_comments(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            groups_file = Path(temp_dir) / "groups.txt"
            groups_file.write_text(
                "# comment\n111 extra-column\n222\n111\n\n333\n",
                encoding="utf-8",
            )
            groups = kb_backfill.load_groups("444,222", str(groups_file))
        self.assertEqual(["444", "222", "111", "333"], groups)

    def test_atomic_json_round_trip(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            path = Path(temp_dir) / "nested" / "report.json"
            value = {"ok": True, "中文": "保留"}
            kb_backfill.atomic_write_json(path, value)
            self.assertEqual(value, json.loads(path.read_text(encoding="utf-8")))
            self.assertFalse(path.with_name(path.name + ".tmp").exists())

    def test_checkpoint_resets_when_base_changes(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            path = Path(temp_dir) / "checkpoint.json"
            first = kb_backfill.checkpoint_template("http://a")
            first["groups"]["1"] = {"status": "completed"}
            kb_backfill.atomic_write_json(path, first)

            kept = kb_backfill.load_checkpoint(path, "http://a")
            reset = kb_backfill.load_checkpoint(path, "http://b")
        self.assertIn("1", kept["groups"])
        self.assertEqual({}, reset["groups"])

    def test_token_precedence_and_missing_error(self):
        with mock.patch.dict(os.environ, {"QQAI_TOKEN": "from-env"}, clear=False):
            self.assertEqual("from-env", kb_backfill.resolve_token())
            self.assertEqual("explicit", kb_backfill.resolve_token(token="explicit"))
            with mock.patch.dict(os.environ, {"QQAI_TOKEN": ""}, clear=False):
                with self.assertRaises(kb_backfill.BackfillError):
                    kb_backfill.resolve_token()


class _FlakyHandler(BaseHTTPRequestHandler):
    attempts = 0

    def do_GET(self):
        type(self).attempts += 1
        if type(self).attempts == 1:
            self.send_response(503)
            self.end_headers()
            return
        body = json.dumps({"code": 200, "data": {"ok": True}}).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, format, *args):
        return


class BackfillNetworkTests(unittest.TestCase):
    def test_request_json_retries_transient_http_error(self):
        _FlakyHandler.attempts = 0
        server = ThreadingHTTPServer(("127.0.0.1", 0), _FlakyHandler)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            data = kb_backfill.request_json(
                "GET",
                f"http://127.0.0.1:{server.server_port}/health",
                "test-token",
                retries=2,
                retry_backoff=0.01,
            )
        finally:
            server.shutdown()
            server.server_close()
            thread.join(timeout=2)
        self.assertTrue(data["ok"])
        self.assertEqual(2, _FlakyHandler.attempts)

    def test_wait_for_progress_requires_pending_drop(self):
        responses = iter([
            {"pending": 10, "indexed": 5},
            {"pending": 7, "indexed": 8},
            {"pending": 7, "indexed": 8},
        ])

        def reader(*_args, **_kwargs):
            return next(responses)

        data = kb_backfill.wait_for_progress(
            "http://unused",
            "token",
            "1",
            baseline_pending=10,
            interval=0.01,
            stable_seconds=0.01,
            wait_timeout=1,
            status_reader=reader,
        )
        self.assertEqual(7, data["pending"])

    def test_wait_for_progress_times_out_without_drop(self):
        def reader(*_args, **_kwargs):
            return {"pending": 10, "indexed": 5}

        with self.assertRaises(kb_backfill.BackfillError):
            kb_backfill.wait_for_progress(
                "http://unused",
                "token",
                "1",
                baseline_pending=10,
                interval=0.01,
                stable_seconds=0.01,
                wait_timeout=0.05,
                status_reader=reader,
            )

    def test_wait_for_progress_has_short_residual_deadline(self):
        def reader(*_args, **_kwargs):
            return {"pending": 10, "indexed": 5}

        with self.assertRaises(kb_backfill.NoProgressError):
            kb_backfill.wait_for_progress(
                "http://unused",
                "token",
                "1",
                baseline_pending=10,
                interval=0.01,
                stable_seconds=0.01,
                wait_timeout=1,
                no_progress_timeout=0.03,
                status_reader=reader,
            )

    def test_run_backfill_records_queued_residual_without_error(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            args = kb_backfill.build_parser().parse_args([
                "--token", "test-token",
                "--groups", "1",
                "--batch", "1",
                "--no-progress-timeout", "1",
                "--checkpoint-file", str(Path(temp_dir) / "checkpoint.json"),
                "--report-file", str(Path(temp_dir) / "report.json"),
            ])
            with mock.patch.object(kb_backfill, "get_group_status",
                                   return_value={"pending": 1, "indexed": 0}), \
                    mock.patch.object(kb_backfill, "reindex_group", return_value=1), \
                    mock.patch.object(kb_backfill, "wait_for_progress",
                                      side_effect=kb_backfill.NoProgressError("no drop")):
                report, exit_code = kb_backfill.run_backfill(args)
        self.assertEqual(0, exit_code)
        self.assertEqual(1, report["queuedTotal"])
        self.assertEqual("residual", report["groups"][0]["status"])


if __name__ == "__main__":
    unittest.main()
