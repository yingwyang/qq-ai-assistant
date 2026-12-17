import unittest

from eval_neighbors import collect, flatten_evidence, summarize


class EvalNeighborsTest(unittest.TestCase):
    def test_flatten_anchors_first_then_unique_neighbors(self):
        hits = [
            {"messageId": 1, "content": "A", "neighbors": [
                {"messageId": 3, "content": "C-neighbor"}, {"messageId": 2, "content": "B"}]},
            {"messageId": 2, "content": "B-full", "neighbors": [{"messageId": 4, "content": "D"}]},
        ]
        self.assertEqual([(1, "A"), (2, "B-full"), (3, "C-neighbor"), (4, "D")],
                         flatten_evidence(hits))

    def test_coverage_counts_neighbor_only_rescue_without_changing_anchor_metric(self):
        items = [
            {"id": "q1", "type": "fact", "group_id": "g", "question": "one", "gold_message_ids": [1]},
            {"id": "q2", "type": "fact", "group_id": "g", "question": "two", "gold_message_ids": [3]},
            {"id": "q3", "type": "decision", "group_id": "g", "question": "three", "gold_message_ids": [4, 5]},
        ]
        responses = {
            "one": [{"messageId": 1, "content": "a"}],
            "two": [{"messageId": 2, "content": "hit", "neighbors": [{"messageId": 3, "content": "gold-neighbor"}]}],
            "three": [{"messageId": 2, "content": "hit", "neighbors": [{"messageId": 4, "content": "gold"}]}],
        }
        rows = collect(items, lambda gid, q, k: responses[q], 5)
        s = summarize(rows, 5)
        self.assertEqual(3, s["questions"])
        self.assertEqual(1, s["anchorHits"])
        self.assertEqual(3, s["evidenceHits"])
        self.assertEqual(2, s["rescuedByNeighborhood"])
        self.assertEqual(["q2", "q3"], s["rescuedIds"])
        self.assertAlmostEqual(0.3333, s["anchorRecall"], places=4)
        self.assertEqual(1.0, s["evidenceRecall"])
        self.assertEqual(1, s["byType"]["fact"]["rescuedByNeighbor"])
        self.assertEqual(0, s["byType"]["decision"]["anchorHits"])
        self.assertEqual(1, s["byType"]["decision"]["rescuedByNeighbor"])


if __name__ == "__main__":
    unittest.main()
