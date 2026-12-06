from __future__ import annotations

import argparse
import csv
import hashlib
import json
import math
from collections import Counter
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path

import joblib
import numpy as np
import torch
from sklearn.ensemble import IsolationForest
from sklearn.preprocessing import StandardScaler

from .training import Autoencoder, metrics, reconstruction_scores, select_threshold, train_autoencoder


SCHEMA_VERSION = "external-features/v1"
FEATURE_NAMES = ("value", "delta", "rolling_mean", "rolling_std", "rolling_zscore", "slope_5", "interval_seconds", "hour_sin", "hour_cos")
SELECTED_CATEGORIES = ("changepoint_data", "concept_drift_data", "low_signal-to-noise_ratio_data", "periodic_data", "staircase_data")
MAX_FILES_PER_CATEGORY = 8
MAX_ROWS_PER_FILE = 2_000


@dataclass(frozen=True)
class Point:
    timestamp_ms: int
    value: float


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def feature_rows(points: list[Point]) -> list[dict[str, float | str]]:
    """Pure feature conversion: this function has no label/truth input by design."""
    output = []
    values = np.asarray([point.value for point in points], dtype=float)
    for index, point in enumerate(points):
        window = values[max(0, index - 11):index + 1]
        mean, std = float(np.mean(window)), float(np.std(window))
        previous = values[index - 1] if index else values[index]
        old = values[max(0, index - 5)]
        instant = datetime.fromtimestamp(point.timestamp_ms / 1000, tz=timezone.utc)
        output.append({
            "timestamp": instant.isoformat().replace("+00:00", "Z"), "value": point.value,
            "delta": float(point.value - previous), "rolling_mean": mean, "rolling_std": std,
            "rolling_zscore": float((point.value - mean) / std) if std > 0 else 0.0,
            "slope_5": float((point.value - old) / max(1, min(index, 5))),
            "interval_seconds": float((point.timestamp_ms - points[index - 1].timestamp_ms) / 1000) if index else math.nan,
            "hour_sin": math.sin(2 * math.pi * instant.hour / 24), "hour_cos": math.cos(2 * math.pi * instant.hour / 24),
        })
    return output


def _split(run_id: str) -> str:
    bucket = int(hashlib.sha256(run_id.encode()).hexdigest(), 16) % 5
    return "train" if bucket < 3 else "validation" if bucket == 3 else "test"


def adapt(source_root: Path, output: Path, source_zip: Path | None = None) -> dict:
    files = []
    for category in SELECTED_CATEGORIES:
        candidates = sorted((source_root / category).glob("*.csv"))
        if len(candidates) <= MAX_FILES_PER_CATEGORY:
            files.extend(candidates)
        else:
            indexes = sorted({round(index * (len(candidates) - 1) / (MAX_FILES_PER_CATEGORY - 1)) for index in range(MAX_FILES_PER_CATEGORY)})
            files.extend(candidates[index] for index in indexes)
    if not files:
        raise ValueError(f"no GAIA CSV files found under {source_root}")
    output.mkdir(parents=True, exist_ok=True)
    feature_path, truth_path = output / "features.csv", output / "truth.csv"
    quality = Counter(); split_counts = Counter(); category_counts = Counter(); file_manifest = []
    with feature_path.open("w", encoding="utf-8", newline="") as feature_file, truth_path.open("w", encoding="utf-8", newline="") as truth_file:
        feature_writer = csv.DictWriter(feature_file, fieldnames=["row_id", "run_id", "split", "timestamp", *FEATURE_NAMES]); feature_writer.writeheader()
        truth_writer = csv.DictWriter(truth_file, fieldnames=["row_id", "label", "fault_type"]); truth_writer.writeheader()
        for path in files:
            category, run_id = path.parent.name, f"{path.parent.name}/{path.stem}"
            points, labels = [], []
            with path.open(encoding="utf-8-sig", newline="") as source:
                for row in csv.DictReader(source):
                    try:
                        points.append(Point(int(float(row["timestamp"])), float(row["value"])))
                        labels.append(int(float(row["label"])) != 0)
                    except (KeyError, TypeError, ValueError):
                        quality["dropped_invalid_rows"] += 1
            if len(points) < 12:
                quality["dropped_short_files"] += 1; continue
            if len(points) > MAX_ROWS_PER_FILE:
                indexes = np.linspace(0, len(points) - 1, MAX_ROWS_PER_FILE, dtype=int)
                points = [points[index] for index in indexes]
                labels = [labels[index] for index in indexes]
            converted = feature_rows(points)
            intervals = [row["interval_seconds"] for row in converted[1:] if not math.isnan(float(row["interval_seconds"]))]
            median_interval = float(np.median(intervals)) if intervals else math.nan
            for index, (row, label) in enumerate(zip(converted, labels, strict=True)):
                fraction = index / len(converted)
                split = "train" if fraction < .6 else "validation" if fraction < .8 else "test"
                if index == 0:
                    row["interval_seconds"] = median_interval
                row_id = hashlib.sha256(f"{run_id}:{points[index].timestamp_ms}:{index}".encode()).hexdigest()[:24]
                feature_writer.writerow({"row_id": row_id, "run_id": run_id, "split": split, **row})
                truth_writer.writerow({"row_id": row_id, "label": int(label), "fault_type": category if label else ""})
                split_counts[split] += 1; quality["anomaly_rows" if label else "normal_rows"] += 1
            category_counts[category] += len(points)
            file_manifest.append({"path": path.relative_to(source_root).as_posix(), "sha256": sha256(path), "rows": len(points), "split": "chronological_60_20_20"})
    manifest = {
        "schema_version": SCHEMA_VERSION, "feature_names": list(FEATURE_NAMES), "source_commit": "238a9e24ae0b69e7e05dff112652a3fa62db88fd",
        "source_url": "https://github.com/CloudWise-OpenSource/GAIA-DataSet",
        "source_zip_sha256": sha256(source_zip) if source_zip else None,
        "license_observation": "README says Apache-2.0 but repository LICENSE and GitHub metadata identify GPL-2.0; raw data is not redistributed.",
        "selected_categories": list(SELECTED_CATEGORIES), "excluded_categories": ["linear_data", "partially_stationary_data"],
        "selection_reason": "five distinct labeled anomaly-shape families; eight evenly-spaced filenames per category and 2,000 time-uniform rows per file, selected without labels",
        "sampling": {"max_files_per_category": MAX_FILES_PER_CATEGORY, "max_rows_per_file": MAX_ROWS_PER_FILE, "label_independent": True},
        "split_method": "chronological 60/20/20 within each independent time series; training subsequently filters to normal rows", "split_rows": dict(split_counts),
        "category_rows": dict(category_counts), "quality": dict(quality), "files": file_manifest,
        "features_sha256": sha256(feature_path), "truth_sha256": sha256(truth_path),
    }
    (output / "manifest.json").write_text(json.dumps(manifest, indent=2, ensure_ascii=False, sort_keys=True) + "\n", encoding="utf-8")
    return manifest


def evaluate(output: Path, seed: int = 42, epochs: int = 60) -> dict:
    feature_rows_all = {row["row_id"]: row for row in csv.DictReader((output / "features.csv").open(encoding="utf-8", newline=""))}
    truth_rows = {row["row_id"]: row for row in csv.DictReader((output / "truth.csv").open(encoding="utf-8", newline=""))}
    def split(name: str, normal_only: bool = False):
        rows = [row for row in feature_rows_all.values() if row["split"] == name and (not normal_only or truth_rows[row["row_id"]]["label"] == "0")]
        x = np.asarray([[float(row[key]) for key in FEATURE_NAMES] for row in rows], dtype=np.float32)
        y = np.asarray([truth_rows[row["row_id"]]["label"] == "1" for row in rows], dtype=np.int8)
        return rows, x, y
    _, train_x, _ = split("train", True); validation_rows, validation_x, validation_y = split("validation"); test_rows, test_x, test_y = split("test")
    scaler = StandardScaler().fit(train_x); train_s, validation_s, test_s = map(scaler.transform, (train_x, validation_x, test_x))
    model_dir = output / "models"; model_dir.mkdir(exist_ok=True)
    isolation = IsolationForest(n_estimators=200, random_state=seed, n_jobs=1).fit(train_s)
    if_validation, if_test = -isolation.decision_function(validation_s), -isolation.decision_function(test_s)
    if_threshold, _ = select_threshold(if_validation, validation_y)
    autoencoder, history = train_autoencoder(train_s, seed, epochs)
    ae_validation, ae_test = reconstruction_scores(autoencoder, validation_s), reconstruction_scores(autoencoder, test_s)
    ae_threshold, _ = select_threshold(ae_validation, validation_y)
    rule_test = np.asarray([abs(float(row["rolling_zscore"])) >= 3.5 for row in test_rows])
    predictions = {"rules": rule_test, "isolation_forest": if_test >= if_threshold, "autoencoder": ae_test >= ae_threshold}
    predictions["rules_or_ai"] = predictions["rules"] | predictions["isolation_forest"] | predictions["autoencoder"]
    comparison = {name: metrics(values.astype(float), test_y, .5).__dict__ for name, values in predictions.items()}
    category_detection = {}
    for category in SELECTED_CATEGORIES:
        indexes = [index for index, row in enumerate(test_rows) if truth_rows[row["row_id"]]["fault_type"] == category]
        category_detection[category] = {name: (bool(np.any(values[indexes])) if indexes else None) for name, values in predictions.items()}
    with (output / "test_scores.csv").open("w", encoding="utf-8", newline="") as score_file:
        writer = csv.DictWriter(score_file, fieldnames=["row_id", "label", "fault_type", "rule", "isolation_score", "isolation_threshold", "autoencoder_score", "autoencoder_threshold"])
        writer.writeheader()
        for index, row in enumerate(test_rows):
            truth = truth_rows[row["row_id"]]
            writer.writerow({"row_id": row["row_id"], "label": truth["label"], "fault_type": truth["fault_type"],
                             "rule": int(rule_test[index]), "isolation_score": float(if_test[index]), "isolation_threshold": if_threshold,
                             "autoencoder_score": float(ae_test[index]), "autoencoder_threshold": ae_threshold})
    joblib.dump({"scaler": scaler, "model": isolation}, model_dir / "isolation_forest.joblib")
    torch.save({"input_size": train_s.shape[1], "state_dict": autoencoder.state_dict()}, model_dir / "autoencoder.pt")
    result = {"schema_version": SCHEMA_VERSION, "seed": seed, "epochs": epochs, "thresholds": {"isolation_forest": if_threshold, "autoencoder": ae_threshold},
              "comparison": comparison, "category_detection": category_detection, "final_autoencoder_loss": history[-1],
              "row_counts": {"train_normal": len(train_x), "validation": len(validation_x), "test": len(test_x)}}
    (output / "evaluation.json").write_text(json.dumps(result, indent=2, ensure_ascii=False, sort_keys=True) + "\n", encoding="utf-8")
    return result


def main() -> None:
    parser = argparse.ArgumentParser(); parser.add_argument("--source", type=Path, required=True); parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--source-zip", type=Path); parser.add_argument("--epochs", type=int, default=60)
    args = parser.parse_args(); manifest = adapt(args.source, args.output, args.source_zip); result = evaluate(args.output, epochs=args.epochs)
    print(json.dumps({"manifest": manifest, "evaluation": result}, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
