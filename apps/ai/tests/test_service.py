import json
import tempfile
import unittest
from pathlib import Path

from logguard_ai.schema import FEATURE_NAMES
from logguard_ai.service import FeatureVector, InferenceRequest, ModelRegistry
from logguard_ai.training import train_models


class ServiceTest(unittest.TestCase):
    def _artifacts(self, root: Path) -> Path:
        dataset = root / "dataset"
        for split, labels in {"train": [0] * 8, "validation": [0, 0, 1, 1], "test": [0, 0, 1, 1]}.items():
            feature_path = dataset / "features" / f"{split}.jsonl"; truth_path = dataset / "truth" / f"{split}.jsonl"
            feature_path.parent.mkdir(parents=True, exist_ok=True); truth_path.parent.mkdir(parents=True, exist_ok=True)
            features = []; truth = []
            for index, label in enumerate(labels):
                value = 5.0 if label else index * 0.01
                features.append({"row_id": f"{split}-{index}", "features": {name: value for name in FEATURE_NAMES}})
                truth.append({"row_id": f"{split}-{index}", "label": "anomaly" if label else "normal"})
            feature_path.write_text("\n".join(map(json.dumps, features)) + "\n", encoding="utf-8")
            truth_path.write_text("\n".join(map(json.dumps, truth)) + "\n", encoding="utf-8")
        artifacts = root / "artifacts"; train_models(dataset, artifacts, epochs=2)
        return artifacts

    def test_registry_returns_both_model_results(self):
        with tempfile.TemporaryDirectory() as temporary:
            registry = ModelRegistry(self._artifacts(Path(temporary))); registry.load()
            vector = FeatureVector(**{name: (0.1 if name.startswith("rate_") else 1.0) for name in FEATURE_NAMES})
            results = registry.predict(vector)
            self.assertEqual({"isolation_forest", "autoencoder"}, {result["model"] for result in results})
            self.assertTrue(all(result["latency_ms"] >= 0 for result in results))
            self.assertEqual(1, len({result["feature_snapshot_hash"] for result in results}))

    def test_contract_rejects_ground_truth_and_unknown_fields(self):
        valid_features = {name: 0.0 for name in FEATURE_NAMES}; valid_features["request_count"] = 1
        with self.assertRaises(ValueError):
            InferenceRequest(schema_version="metric-features/v1", site_id="site", bucket_start="2026-01-01T00:00:00Z",
                             bucket_seconds=60, features=valid_features, label="anomaly")


if __name__ == "__main__":
    unittest.main()

