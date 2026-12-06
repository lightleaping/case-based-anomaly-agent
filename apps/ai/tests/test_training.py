import json
import tempfile
import unittest
from pathlib import Path

import numpy as np

from logguard_ai.schema import FEATURE_NAMES
from logguard_ai.training import Autoencoder, metrics, reconstruction_scores, select_threshold, train_autoencoder, train_models


class TrainingTest(unittest.TestCase):
    def test_threshold_is_selected_only_from_supplied_validation_data(self):
        scores = np.asarray([0.1, 0.2, 0.8, 0.9])
        labels = np.asarray([0, 0, 1, 1])
        threshold, result = select_threshold(scores, labels)
        self.assertEqual(0.8, threshold)
        self.assertEqual(1.0, result.f1)

    def test_metrics_count_confusion_matrix(self):
        result = metrics(np.asarray([0.1, 0.7, 0.8]), np.asarray([0, 0, 1]), 0.5)
        self.assertEqual((1, 1, 1, 0), (result.true_positive, result.false_positive, result.true_negative, result.false_negative))

    def test_autoencoder_trains_and_scores_each_row(self):
        values = np.random.default_rng(42).normal(size=(16, 11)).astype(np.float32)
        model, history = train_autoencoder(values, seed=42, epochs=3)
        self.assertIsInstance(model, Autoencoder)
        self.assertEqual(3, len(history))
        self.assertEqual((16,), reconstruction_scores(model, values).shape)

    def test_both_models_train_evaluate_and_persist_artifacts(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            dataset = root / "dataset"
            for split, labels in {"train": [0] * 8, "validation": [0, 0, 1, 1], "test": [0, 0, 1, 1]}.items():
                feature_path = dataset / "features" / f"{split}.jsonl"
                truth_path = dataset / "truth" / f"{split}.jsonl"
                feature_path.parent.mkdir(parents=True, exist_ok=True); truth_path.parent.mkdir(parents=True, exist_ok=True)
                feature_records = []; truth_records = []
                for index, label in enumerate(labels):
                    magnitude = 8.0 if label else index * 0.01
                    feature_records.append({"row_id": f"{split}-{index}", "features": {name: magnitude for name in FEATURE_NAMES}})
                    truth_records.append({"row_id": f"{split}-{index}", "label": "anomaly" if label else "normal"})
                feature_path.write_text("\n".join(map(json.dumps, feature_records)) + "\n", encoding="utf-8")
                truth_path.write_text("\n".join(map(json.dumps, truth_records)) + "\n", encoding="utf-8")

            artifacts = root / "artifacts"
            metadata = train_models(dataset, artifacts, seed=42, epochs=3)

            self.assertEqual({"isolation_forest", "autoencoder"}, set(metadata["models"]))
            self.assertTrue((artifacts / "isolation_forest.joblib").exists())
            self.assertTrue((artifacts / "autoencoder.pt").exists())
            self.assertTrue((artifacts / "metadata.json").exists())


if __name__ == "__main__":
    unittest.main()

