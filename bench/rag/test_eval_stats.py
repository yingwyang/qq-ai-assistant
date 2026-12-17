import os
import tempfile
import unittest

from eval_stats import analyze, aggregate_questions, load_rows, percentile, render_markdown


class EvalStatsTest(unittest.TestCase):
    def rows(self):
        out = []
        for i in range(1, 9):
            out.append({"id": f"q{i}", "type": "fact", "mode": "none", "run": 0, "score": 2})
            out.append({"id": f"q{i}", "type": "fact", "mode": "rag", "run": 0, "score": 4 if i <= 6 else 2})
        return out

    def test_percentile_linear_interpolation(self):
        self.assertEqual(2.5, percentile([1, 2, 3, 4], 0.5))
        self.assertEqual(1.0, percentile([1], 0.95))

    def test_aggregate_rejects_duplicate_run_and_supports_repeats(self):
        rows = self.rows()
        with self.assertRaises(ValueError):
            aggregate_questions(rows + [dict(rows[0])])
        repeated = []
        for i in range(8):
            repeated.append({"id": f"q{i}", "type": "fact", "mode": "rag", "run": 1, "score": 4})
            repeated.append({"id": f"q{i}", "type": "fact", "mode": "rag", "run": 2, "score": 2})
        agg = aggregate_questions(repeated)["rag"]["q0"]
        self.assertEqual([4, 2], agg["scores"])

    def test_paired_improvement_ci_excludes_zero_and_deterministic(self):
        kwargs = dict(reference="rag", resamples=500, permutations=500, seed=7)
        a = analyze(self.rows(), **kwargs)
        b = analyze(self.rows(), **kwargs)
        self.assertEqual(a, b, "固定 seed 必须复现")
        rag = a["modes"]["rag"]
        self.assertEqual(8, rag["n"])
        self.assertAlmostEqual(3.5, rag["meanScore"], places=4)
        self.assertAlmostEqual(0.75, rag["goodRate"], places=4)
        comp = a["comparisons"][0]
        self.assertEqual("none", comp["mode"])
        self.assertAlmostEqual(-1.5, comp["meanDelta"], places=4)
        self.assertTrue(comp["meanDeltaCI95"][0] < comp["meanDelta"] < comp["meanDeltaCI95"][1])
        self.assertGreater(comp["randomizationP"], 0.0)
        self.assertLessEqual(comp["randomizationP"], 1.0)

    def test_zero_errors_count_in_mean_and_markdown_reports_them(self):
        rows = self.rows()
        rows.append({"id": "q9", "type": "fact", "mode": "rag", "run": 0, "score": 0})
        result = analyze(rows, resamples=200, permutations=200)
        rag = result["modes"]["rag"]
        self.assertEqual(1, rag["errors"])
        self.assertAlmostEqual(28 / 9, rag["meanScore"], places=4)
        text = render_markdown(result, "fixture.csv")
        self.assertIn("9/1", text)
        self.assertIn("配对", text)

    def test_invalid_csv_rows_raise(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "bad.csv")
            with open(path, "w", encoding="utf-8") as f:
                f.write("id,mode,score\nq1,rag,5\n")
            rows = load_rows(path)
            self.assertEqual("q1", rows[0]["id"])
            with open(path, "w", encoding="utf-8") as f:
                f.write("id,mode,score\nq1,rag,abc\n")
            with self.assertRaises(ValueError):
                load_rows(path)


if __name__ == "__main__":
    unittest.main()
