import unittest
from unittest.mock import patch

import import_mysql_vectors as importer


class FakeCursor:
    def __init__(self, one=None, rows=None, sql_sink=None):
        self._one = one
        self._rows = rows or []
        self._sql_sink = sql_sink

    def __enter__(self):
        return self

    def __exit__(self, exc_type, exc, tb):
        return False

    def execute(self, sql, params=None):
        if self._sql_sink is not None:
            self._sql_sink.append(sql)

    def fetchone(self):
        return self._one

    def fetchall(self):
        return self._rows


class FakeConnection:
    def __init__(self, one=None, rows=None, sql_sink=None):
        self._cursor = FakeCursor(one=one, rows=rows, sql_sink=sql_sink)

    def cursor(self):
        return self._cursor


class ImportMysqlVectorsTest(unittest.TestCase):
    def test_has_vector_column_uses_schema_metadata(self):
        self.assertTrue(importer.has_vector_column(FakeConnection(one={"total": 1})))
        self.assertFalse(importer.has_vector_column(FakeConnection(one={"total": 0})))

    def test_reembed_query_does_not_select_removed_vector_column(self):
        sqls = []
        rows = [{
            "id": 1, "message_id": 2, "group_id": "g", "chunk_index": 0,
            "chunk_text": "hello", "model": "model", "dim": 2,
            "content_hash": "hash", "platform_message_id": "p", "self_qq": "qq",
            "send_time": None,
        }]
        conn = FakeConnection(rows=rows, sql_sink=sqls)

        result = importer.fetch_batch(conn, 0, 10, 10, "model", 2, include_vector=False)

        self.assertEqual(rows, result)
        self.assertNotIn("e.vector", sqls[0])

    def test_to_point_uses_explicit_vector_without_vector_column(self):
        row = {
            "id": 7, "message_id": 42, "group_id": "g", "chunk_index": 1,
            "chunk_text": "hello", "model": "model", "dim": 2,
            "content_hash": "hash", "platform_message_id": "p", "self_qq": "qq",
            "send_time": None,
        }

        point = importer.to_point(row, "model-v1", [0.1, 0.2])

        self.assertEqual([0.1, 0.2], point.vector)
        self.assertEqual("model-v1", point.payload["model_version"])
        self.assertNotIn("vector", row)

    def test_to_point_rejects_wrong_dimension(self):
        row = {"id": 7, "message_id": 42, "chunk_index": 0, "dim": 2}

        with self.assertRaises(ValueError):
            importer.to_point(row, "model-v1", [0.1])

    @patch("import_mysql_vectors.embedding_request")
    def test_embed_texts_batches_at_sidecar_limit(self, request):
        request.side_effect = lambda _url, _model, texts, _dim, _timeout: [[1.0, 0.0] for _ in texts]
        texts = [f"text-{index}" for index in range(70)]

        vectors = importer.embed_texts("http://embedding/v1", "model", texts, 2, batch_size=100)

        self.assertEqual(70, len(vectors))
        self.assertEqual([64, 6], [len(call.args[2]) for call in request.call_args_list])


if __name__ == "__main__":
    unittest.main()
