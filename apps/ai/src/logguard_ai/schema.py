from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Any

FEATURE_NAMES = (
    "request_count",
    "rate_2xx",
    "rate_4xx",
    "rate_5xx",
    "duration_mean_ms",
    "duration_p50_ms",
    "duration_p95_ms",
    "duration_p99_ms",
    "unique_path_count",
    "collector_lag_seconds",
    "missing_rate",
)


def parse_utc(value: str) -> datetime:
    parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
    if parsed.tzinfo is None or parsed.utcoffset() is None:
        raise ValueError(f"timestamp must include UTC offset: {value}")
    return parsed.astimezone(timezone.utc)


@dataclass(frozen=True)
class FeatureRow:
    row_id: str
    run_id: str
    bucket_start: datetime
    features: dict[str, float]

    @classmethod
    def from_mapping(cls, row: dict[str, str]) -> "FeatureRow":
        unknown = set(row) - {"row_id", "run_id", "bucket_start", *FEATURE_NAMES}
        if unknown:
            raise ValueError(f"unknown feature columns: {sorted(unknown)}")
        missing = {"row_id", "run_id", "bucket_start", *FEATURE_NAMES} - set(row)
        if missing:
            raise ValueError(f"missing feature columns: {sorted(missing)}")
        features = {name: float(row[name]) for name in FEATURE_NAMES}
        if features["request_count"] < 0 or not 0 <= features["missing_rate"] <= 1:
            raise ValueError("invalid feature range")
        return cls(row["row_id"], row["run_id"], parse_utc(row["bucket_start"]), features)

    def to_json(self) -> dict[str, Any]:
        return {
            "row_id": self.row_id,
            "run_id": self.run_id,
            "bucket_start": self.bucket_start.isoformat().replace("+00:00", "Z"),
            "features": self.features,
        }


@dataclass(frozen=True)
class Truth:
    run_id: str
    label: str
    fault_type: str | None

    @property
    def is_anomaly(self) -> bool:
        return self.label == "anomaly"

