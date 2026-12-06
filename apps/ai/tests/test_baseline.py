import json
import tempfile
import unittest
from pathlib import Path

from logguard_ai.baseline import evaluate, score_dataset


class BaselineTest(unittest.TestCase):
    def test_error_and_latency_rules_include_reasons(self):
        verdict = evaluate({
            "request_count": 100, "rate_5xx": 0.25, "duration_p95_ms": 2500,
            "collector_lag_seconds": 0, "missing_rate": 0,
        })
        self.assertTrue(verdict.is_anomaly)
        self.assertEqual("danger", verdict.severity)
        self.assertEqual(2, len(verdict.reasons))

    def test_metrics_are_computed_from_separate_truth_file(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            features = root / "features.jsonl"
            truth = root / "truth.jsonl"
            normal = {"request_count": 100, "rate_5xx": 0, "duration_p95_ms": 100, "collector_lag_seconds": 0, "missing_rate": 0}
            anomaly = {**normal, "rate_5xx": 0.5}
            features.write_text("\n".join(json.dumps({"row_id": key, "features": value}) for key, value in (("n", normal), ("a", anomaly))) + "\n", encoding="utf-8")
            truth.write_text("\n".join(json.dumps({"row_id": key, "label": label}) for key, label in (("n", "normal"), ("a", "anomaly"))) + "\n", encoding="utf-8")
            metrics = score_dataset(features, truth)
            self.assertEqual(1.0, metrics["f1"])


if __name__ == "__main__":
    unittest.main()

