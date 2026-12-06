from __future__ import annotations

import argparse
import csv
import hashlib
import json
from datetime import datetime, timedelta, timezone
from pathlib import Path

import joblib
import numpy as np
import torch

from .baseline import evaluate as evaluate_rule
from .dataset import build_dataset
from .schema import FEATURE_NAMES
from .training import Autoencoder, load_split, metrics, reconstruction_scores, train_models


FAULTS = ("http_5xx", "latency", "traffic_drop", "burst", "intermittent")


def generate_sources(output: Path, seed: int = 42) -> tuple[Path, Path]:
    output.mkdir(parents=True, exist_ok=True)
    features_path, truth_path = output / "features.csv", output / "truth.csv"
    rng = np.random.default_rng(seed)
    fieldnames = ["row_id", "run_id", "bucket_start", *FEATURE_NAMES]
    start = datetime(2026, 1, 1, tzinfo=timezone.utc)
    with features_path.open("w", encoding="utf-8", newline="") as feature_file, truth_path.open("w", encoding="utf-8", newline="") as truth_file:
        features = csv.DictWriter(feature_file, fieldnames=fieldnames); features.writeheader()
        truth = csv.DictWriter(truth_file, fieldnames=["run_id", "label", "fault_type"]); truth.writeheader()
        for run_index in range(50):
            run_id = f"internal-{run_index:02d}"
            # Keep the chronological 60% training partition strictly normal.
            anomalous = run_index >= 30 and run_index % 2 == 1
            fault = FAULTS[((run_index - 31) // 2) % len(FAULTS)] if anomalous else ""
            truth.writerow({"run_id": run_id, "label": "anomaly" if anomalous else "normal", "fault_type": fault})
            for minute in range(12):
                request_count = max(1.0, rng.normal(600, 35))
                rate_5xx = max(0.0, rng.normal(.008, .003))
                rate_4xx = max(0.0, rng.normal(.025, .006))
                p95 = max(80.0, rng.normal(340, 35))
                mean = max(40.0, rng.normal(150, 15))
                unique_paths = max(1.0, rng.normal(18, 2))
                lag, missing = max(0.0, rng.normal(2, .4)), max(0.0, rng.normal(.01, .004))
                if fault == "http_5xx": rate_5xx = .22 + minute * .002
                elif fault == "latency": mean, p95 = 950 + minute * 10, 2600 + minute * 30
                elif fault == "traffic_drop": request_count = 65 + minute
                elif fault == "burst": request_count, unique_paths = 1800 + minute * 15, 55 + minute
                elif fault == "intermittent":
                    # Each spike is below the 10% rule, but the multivariate pattern repeats.
                    rate_5xx, p95, missing = (.085 if minute % 2 else .075), 1050 + minute * 20, .08
                rate_2xx = max(0.0, 1.0 - rate_4xx - rate_5xx)
                row = {
                    "row_id": f"{run_id}-{minute:02d}", "run_id": run_id,
                    "bucket_start": (start + timedelta(days=run_index, minutes=minute)).isoformat().replace("+00:00", "Z"),
                    "request_count": request_count, "rate_2xx": rate_2xx, "rate_4xx": rate_4xx, "rate_5xx": rate_5xx,
                    "duration_mean_ms": mean, "duration_p50_ms": mean * .85, "duration_p95_ms": p95,
                    "duration_p99_ms": p95 * 1.25, "unique_path_count": unique_paths,
                    "collector_lag_seconds": lag, "missing_rate": min(1.0, missing),
                }
                features.writerow(row)
    return features_path, truth_path


def _sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def run(output: Path, seed: int = 42, epochs: int = 80) -> dict:
    sources = output / "source"
    features_path, truth_path = generate_sources(sources, seed)
    dataset_dir, artifact_dir = output / "dataset", output / "models"
    dataset_manifest = build_dataset(features_path, truth_path, dataset_dir)
    model_metadata = train_models(dataset_dir, artifact_dir, seed=seed, epochs=epochs)
    test_x, test_y, row_ids = load_split(dataset_dir, "test")
    records = [json.loads(line) for line in (dataset_dir / "features" / "test.jsonl").read_text(encoding="utf-8").splitlines() if line]
    truths = {row["row_id"]: row for row in (json.loads(line) for line in (dataset_dir / "truth" / "test.jsonl").read_text(encoding="utf-8").splitlines() if line)}
    bundle = joblib.load(artifact_dir / "isolation_forest.joblib")
    scaled = bundle["scaler"].transform(test_x)
    isolation_scores = -bundle["model"].decision_function(scaled)
    checkpoint = torch.load(artifact_dir / "autoencoder.pt", weights_only=True)
    autoencoder = Autoencoder(checkpoint["input_size"]); autoencoder.load_state_dict(checkpoint["state_dict"])
    autoencoder_scores = reconstruction_scores(autoencoder, scaled)
    thresholds = {name: model_metadata["models"][name]["threshold"] for name in ("isolation_forest", "autoencoder")}
    rule_predictions = np.asarray([evaluate_rule(row["features"]).is_anomaly for row in records])
    if_predictions = isolation_scores >= thresholds["isolation_forest"]
    ae_predictions = autoencoder_scores >= thresholds["autoencoder"]
    predictions = {"rules": rule_predictions, "isolation_forest": if_predictions, "autoencoder": ae_predictions,
                   "rules_or_ai": rule_predictions | if_predictions | ae_predictions}
    comparison = {name: metrics(values.astype(float), test_y, .5).__dict__ for name, values in predictions.items()}
    fault_detection = {}
    for fault in FAULTS:
        indexes = [i for i, row_id in enumerate(row_ids) if truths[row_id].get("fault_type") == fault]
        if indexes:
            fault_detection[fault] = {name: bool(np.any(values[indexes])) for name, values in predictions.items()}
    with (output / "test_scores.csv").open("w", encoding="utf-8", newline="") as score_file:
        writer = csv.DictWriter(score_file, fieldnames=["row_id", "label", "fault_type", "rule", "isolation_score", "isolation_threshold", "autoencoder_score", "autoencoder_threshold"])
        writer.writeheader()
        for index, row_id in enumerate(row_ids):
            truth = truths[row_id]
            writer.writerow({"row_id": row_id, "label": int(test_y[index]), "fault_type": truth.get("fault_type") or "",
                             "rule": int(rule_predictions[index]), "isolation_score": float(isolation_scores[index]),
                             "isolation_threshold": thresholds["isolation_forest"], "autoencoder_score": float(autoencoder_scores[index]),
                             "autoencoder_threshold": thresholds["autoencoder"]})
    result = {
        "experiment": "internal-synthetic-v1", "seed": seed, "epochs": epochs,
        "source_sha256": {"features": _sha256(features_path), "truth": _sha256(truth_path)},
        "dataset_manifest": dataset_manifest, "models": model_metadata["models"],
        "test_comparison": comparison, "fault_detection": fault_detection,
        "detected_fault_types": {name: sum(values.get(name, False) for values in fault_detection.values()) for name in predictions},
        "normal_alerts_per_hour": {name: comparison[name]["false_positive"] / max(1, int(np.sum(~test_y.astype(bool)))) * 60 for name in predictions},
    }
    output.mkdir(parents=True, exist_ok=True)
    (output / "results.json").write_text(json.dumps(result, indent=2, ensure_ascii=False, sort_keys=True) + "\n", encoding="utf-8")
    return result


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, required=True); parser.add_argument("--seed", type=int, default=42)
    parser.add_argument("--epochs", type=int, default=80)
    args = parser.parse_args(); print(json.dumps(run(args.output, args.seed, args.epochs), indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
