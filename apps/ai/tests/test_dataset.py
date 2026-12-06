import csv
import json
import tempfile
import unittest
from datetime import datetime, timedelta, timezone
from pathlib import Path

from logguard_ai.dataset import build_dataset
from logguard_ai.schema import FEATURE_NAMES


class DatasetTest(unittest.TestCase):
    def test_split_is_chronological_run_safe_and_train_is_normal_only(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            features = root / "features.csv"
            truth = root / "truth.csv"
            start = datetime(2026, 1, 1, tzinfo=timezone.utc)
            with features.open("w", encoding="utf-8", newline="") as target:
                writer = csv.DictWriter(target, fieldnames=["row_id", "run_id", "bucket_start", *FEATURE_NAMES])
                writer.writeheader()
                for run_index in range(10):
                    for row_index in range(2):
                        row = {name: 0.0 for name in FEATURE_NAMES}
                        row.update({
                            "row_id": f"row-{run_index}-{row_index}", "run_id": f"run-{run_index:02d}",
                            "bucket_start": (start + timedelta(hours=run_index, minutes=row_index)).isoformat(),
                            "request_count": 100, "rate_2xx": 1, "unique_path_count": 3,
                        })
                        writer.writerow(row)
            with truth.open("w", encoding="utf-8", newline="") as target:
                writer = csv.DictWriter(target, fieldnames=["run_id", "label", "fault_type"])
                writer.writeheader()
                for run_index in range(10):
                    writer.writerow({"run_id": f"run-{run_index:02d}", "label": "normal" if run_index < 6 else "anomaly", "fault_type": "" if run_index < 6 else "S1"})

            manifest = build_dataset(features, truth, root / "dataset")

            self.assertEqual(6, len(manifest["splits"]["train"]))
            self.assertFalse(set(manifest["splits"]["train"]) & set(manifest["splits"]["test"]))
            train_truth = [json.loads(line) for line in (root / "dataset/truth/train.jsonl").read_text(encoding="utf-8").splitlines()]
            self.assertTrue(train_truth)
            self.assertEqual({"normal"}, {record["label"] for record in train_truth})

    def test_duplicate_rows_are_rejected(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            features = root / "features.csv"
            fields = ["row_id", "run_id", "bucket_start", *FEATURE_NAMES]
            row = {name: 0 for name in FEATURE_NAMES}
            row.update({"row_id": "same", "run_id": "run", "bucket_start": "2026-01-01T00:00:00Z"})
            with features.open("w", encoding="utf-8", newline="") as target:
                writer = csv.DictWriter(target, fieldnames=fields); writer.writeheader(); writer.writerow(row); writer.writerow(row)
            truth = root / "truth.csv"
            truth.write_text("run_id,label,fault_type\nrun,normal,\n", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "duplicate row_id"):
                build_dataset(features, truth, root / "output")


if __name__ == "__main__":
    unittest.main()

