from __future__ import annotations

import argparse
import csv
import hashlib
import json
from collections import Counter
from dataclasses import asdict
from datetime import datetime, timezone
from pathlib import Path
from typing import Iterable

from . import FEATURE_SCHEMA_VERSION
from .schema import FEATURE_NAMES, FeatureRow, Truth


def _sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def load_features(path: Path) -> list[FeatureRow]:
    with path.open(encoding="utf-8", newline="") as source:
        rows = [FeatureRow.from_mapping(dict(row)) for row in csv.DictReader(source)]
    if not rows:
        raise ValueError("feature file is empty")
    row_ids = [row.row_id for row in rows]
    if len(row_ids) != len(set(row_ids)):
        raise ValueError("duplicate row_id")
    return rows


def load_truth(path: Path) -> dict[str, Truth]:
    with path.open(encoding="utf-8", newline="") as source:
        result: dict[str, Truth] = {}
        for row in csv.DictReader(source):
            if set(row) != {"run_id", "label", "fault_type"}:
                raise ValueError("truth columns must be run_id,label,fault_type")
            if row["label"] not in {"normal", "anomaly"}:
                raise ValueError(f"invalid label: {row['label']}")
            if row["run_id"] in result:
                raise ValueError(f"duplicate truth run: {row['run_id']}")
            result[row["run_id"]] = Truth(row["run_id"], row["label"], row["fault_type"] or None)
    return result


def temporal_run_split(rows: Iterable[FeatureRow]) -> dict[str, list[str]]:
    starts: dict[str, datetime] = {}
    for row in rows:
        starts[row.run_id] = min(starts.get(row.run_id, row.bucket_start), row.bucket_start)
    ordered = sorted(starts, key=lambda run_id: (starts[run_id], run_id))
    if len(ordered) < 5:
        raise ValueError("at least five independent runs are required")
    train_end = max(1, int(len(ordered) * 0.6))
    validation_end = max(train_end + 1, int(len(ordered) * 0.8))
    validation_end = min(validation_end, len(ordered) - 1)
    return {
        "train": ordered[:train_end],
        "validation": ordered[train_end:validation_end],
        "test": ordered[validation_end:],
    }


def validate_split(splits: dict[str, list[str]], truth: dict[str, Truth]) -> None:
    run_sets = {name: set(runs) for name, runs in splits.items()}
    if run_sets["train"] & run_sets["validation"] or run_sets["train"] & run_sets["test"] or run_sets["validation"] & run_sets["test"]:
        raise ValueError("run leakage across splits")
    unknown = set().union(*run_sets.values()) - set(truth)
    if unknown:
        raise ValueError(f"missing truth for runs: {sorted(unknown)}")


def _write_jsonl(path: Path, records: Iterable[dict]) -> int:
    path.parent.mkdir(parents=True, exist_ok=True)
    count = 0
    with path.open("w", encoding="utf-8", newline="\n") as output:
        for record in records:
            output.write(json.dumps(record, ensure_ascii=False, sort_keys=True) + "\n")
            count += 1
    return count


def build_dataset(features_path: Path, truth_path: Path, output_dir: Path) -> dict:
    rows = load_features(features_path)
    truth = load_truth(truth_path)
    splits = temporal_run_split(rows)
    validate_split(splits, truth)
    counts: dict[str, int] = {}
    label_counts: dict[str, dict[str, int]] = {}
    for split, run_ids in splits.items():
        allowed = set(run_ids)
        split_rows = [row for row in rows if row.run_id in allowed]
        if split == "train":
            split_rows = [row for row in split_rows if not truth[row.run_id].is_anomaly]
            if not split_rows:
                raise ValueError("training split contains no normal rows")
        counts[split] = _write_jsonl(output_dir / "features" / f"{split}.jsonl", (row.to_json() for row in split_rows))
        truth_records = (
            {"row_id": row.row_id, "run_id": row.run_id, **asdict(truth[row.run_id])}
            for row in split_rows
        )
        _write_jsonl(output_dir / "truth" / f"{split}.jsonl", truth_records)
        label_counts[split] = dict(Counter(truth[row.run_id].label for row in split_rows))
    manifest = {
        "dataset_version": datetime.now(timezone.utc).strftime("dataset-%Y%m%dT%H%M%SZ"),
        "feature_schema_version": FEATURE_SCHEMA_VERSION,
        "feature_names": list(FEATURE_NAMES),
        "source": {"features_sha256": _sha256(features_path), "truth_sha256": _sha256(truth_path)},
        "split_method": "chronological_by_run_60_20_20",
        "splits": splits,
        "row_counts": counts,
        "label_counts": label_counts,
        "training_policy": "normal_rows_only",
    }
    output_dir.mkdir(parents=True, exist_ok=True)
    (output_dir / "manifest.json").write_text(json.dumps(manifest, indent=2, ensure_ascii=False, sort_keys=True) + "\n", encoding="utf-8")
    return manifest


def main() -> None:
    parser = argparse.ArgumentParser(description="Build a leakage-safe LogGuard dataset")
    parser.add_argument("--features", type=Path, required=True)
    parser.add_argument("--truth", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    manifest = build_dataset(args.features, args.truth, args.output)
    print(json.dumps(manifest, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()

