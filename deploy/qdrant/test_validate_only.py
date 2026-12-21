import sys
import unittest
from types import SimpleNamespace
from unittest.mock import Mock, patch

import import_mysql_vectors as importer


class ValidateOnlyTest(unittest.TestCase):
    def setUp(self):
        self.argv = ["importer", "--model-version", "fixture", "--validate-only",
                     "--collection", "existing", "--alias", "live"]
        self.client = Mock()
        self.client.get_collection.return_value.config.params.vectors.size = 512
        self.client.get_aliases.return_value.aliases = [SimpleNamespace(alias_name="live", collection_name="existing")]
        self.client.count.return_value.count = 42
        self.reconcile = Mock(return_value=True)
        self.checkpoint = Mock(return_value={"collection": "existing", "max_id": 11})

    def validate(self, *extra):
        with patch.object(sys, "argv", self.argv + list(extra)), \
                patch.multiple(importer, parse_env=Mock(return_value={"QDRANT_API_KEY": "fixture"}),
                               mysql_connect=Mock(), QdrantClient=Mock(return_value=self.client),
                               max_embedding_id=Mock(return_value=42), source_count=Mock(return_value=42),
                               load_checkpoint=self.checkpoint, reconcile=self.reconcile,
                               has_vector_column=Mock(return_value=True), create=True):
            result = importer.main()
        for call in self.client.method_calls:
            self.assertIn(call[0], {"collection_exists", "get_collection", "get_aliases", "count"})
        return result

    def test_checkpoint_scope_does_not_touch_alias_or_indexes(self):
        self.assertEqual(0, self.validate())
        self.assertEqual(11, self.reconcile.call_args.args[3])

    def test_current_ignores_checkpoint(self):
        self.assertEqual(0, self.validate("--validate-current"))
        self.checkpoint.assert_not_called()
        self.assertEqual(42, self.reconcile.call_args.args[3])

    def test_missing_collection_is_not_created(self):
        self.client.collection_exists.return_value = False
        self.assertEqual(2, self.validate())

    def test_wrong_alias_is_not_repaired(self):
        self.client.get_aliases.return_value.aliases = []
        self.assertEqual(2, self.validate())

    def test_extra_points_above_cutoff_fail(self):
        self.client.count.return_value.count = 43
        self.assertEqual(2, self.validate("--validate-current"))

    def test_failed_reconciliation_is_read_only(self):
        self.reconcile.return_value = False
        self.assertEqual(2, self.validate())

    def test_mutating_flags_rejected_before_connecting(self):
        for flag in ("--recreate", "--reset-checkpoint"):
            with self.subTest(flag=flag), self.assertRaises(SystemExit) as exc:
                self.validate(flag)
            self.assertEqual(2, exc.exception.code)
        self.client.assert_not_called()


if __name__ == "__main__":
    unittest.main()
