from __future__ import annotations

import argparse
import json
from dataclasses import dataclass
from pathlib import Path


@dataclass(frozen=True)
class RuleVerdict:
    is_anomaly: bool
    severity: str
    reasons: tuple[str, ...]


def evaluate(features: dict[str, float]) -> RuleVerdict:
    requests = features["request_count"]
    reasons: list[str] = []
    if requests >= 20 and features["rate_5xx"] > 0.10:
        reasons.append("5xx_rate_above_10_percent")
    if requests >= 5 and features["duration_p95_ms"] > 2_000:
        reasons.append("p95_latency_above_2000ms")
    if features["collector_lag_seconds"] > 30 or features["missing_rate"] > 0.20:
        reasons.append("collection_quality_degraded")
    severity = "danger" if len(reasons) >= 2 or "5xx_rate_above_10_percent" in reasons else "warning"
    return RuleVerdict(bool(reasons), severity if reasons else "info", tuple(reasons))


def score_dataset(feature_file: Path, truth_file: Path) -> dict[str, float | int]:
    truth = {record["row_id"]: record["label"] for record in _read_jsonl(truth_file)}
    tp = fp = tn = fn = 0
    for row in _read_jsonl(feature_file):
        predicted = evaluate(row["features"]).is_anomaly
        actual = truth[row["row_id"]] == "anomaly"
        tp += int(predicted and actual)
        fp += int(predicted and not actual)
        tn += int(not predicted and not actual)
        fn += int(not predicted and actual)
    precision = tp / (tp + fp) if tp + fp else 0.0
    recall = tp / (tp + fn) if tp + fn else 0.0
    return {"tp": tp, "fp": fp, "tn": tn, "fn": fn, "precision": precision, "recall": recall,
            "f1": 2 * precision * recall / (precision + recall) if precision + recall else 0.0}


def _read_jsonl(path: Path):
    with path.open(encoding="utf-8") as source:
        for line in source:
            if line.strip():
                yield json.loads(line)


def main() -> None:
    parser = argparse.ArgumentParser(description="Evaluate the LogGuard rule baseline")
    parser.add_argument("--features", type=Path, required=True)
    parser.add_argument("--truth", type=Path, required=True)
    args = parser.parse_args()
    print(json.dumps(score_dataset(args.features, args.truth), indent=2, sort_keys=True))


if __name__ == "__main__":
    main()

