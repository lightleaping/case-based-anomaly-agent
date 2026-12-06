from __future__ import annotations

import argparse
import json
import random
import time
from dataclasses import asdict, dataclass
from pathlib import Path

import joblib
import numpy as np
import torch
from sklearn.ensemble import IsolationForest
from sklearn.preprocessing import StandardScaler
from torch import nn

from . import FEATURE_SCHEMA_VERSION
from .schema import FEATURE_NAMES


@dataclass(frozen=True)
class Metrics:
    precision: float
    recall: float
    f1: float
    false_positive_rate: float
    true_positive: int
    false_positive: int
    true_negative: int
    false_negative: int


def metrics(scores: np.ndarray, labels: np.ndarray, threshold: float) -> Metrics:
    predicted = scores >= threshold
    actual = labels.astype(bool)
    tp = int(np.sum(predicted & actual)); fp = int(np.sum(predicted & ~actual))
    tn = int(np.sum(~predicted & ~actual)); fn = int(np.sum(~predicted & actual))
    precision = tp / (tp + fp) if tp + fp else 0.0
    recall = tp / (tp + fn) if tp + fn else 0.0
    f1 = 2 * precision * recall / (precision + recall) if precision + recall else 0.0
    fpr = fp / (fp + tn) if fp + tn else 0.0
    return Metrics(precision, recall, f1, fpr, tp, fp, tn, fn)


def select_threshold(scores: np.ndarray, labels: np.ndarray) -> tuple[float, Metrics]:
    if len(scores) != len(labels) or not len(scores):
        raise ValueError("scores and labels must be non-empty and aligned")
    candidates = np.unique(scores)
    ranked = [(metrics(scores, labels, float(value)), float(value)) for value in candidates]
    best, threshold = max(ranked, key=lambda item: (item[0].f1, -item[0].false_positive_rate, item[1]))
    return threshold, best


def load_split(dataset_dir: Path, split: str) -> tuple[np.ndarray, np.ndarray, list[str]]:
    feature_records = _read_jsonl(dataset_dir / "features" / f"{split}.jsonl")
    truth_records = {record["row_id"]: record for record in _read_jsonl(dataset_dir / "truth" / f"{split}.jsonl")}
    row_ids = [record["row_id"] for record in feature_records]
    if set(row_ids) != set(truth_records):
        raise ValueError(f"feature/truth row mismatch in {split}")
    values = np.asarray([[record["features"][name] for name in FEATURE_NAMES] for record in feature_records], dtype=np.float32)
    labels = np.asarray([truth_records[row_id]["label"] == "anomaly" for row_id in row_ids], dtype=np.int8)
    return values, labels, row_ids


class Autoencoder(nn.Module):
    def __init__(self, input_size: int):
        super().__init__()
        hidden = max(4, input_size // 2)
        latent = max(2, hidden // 2)
        self.network = nn.Sequential(
            nn.Linear(input_size, hidden), nn.ReLU(), nn.Linear(hidden, latent),
            nn.ReLU(), nn.Linear(latent, hidden), nn.ReLU(), nn.Linear(hidden, input_size),
        )

    def forward(self, values: torch.Tensor) -> torch.Tensor:
        return self.network(values)


def train_autoencoder(values: np.ndarray, seed: int, epochs: int) -> tuple[Autoencoder, list[float]]:
    torch.manual_seed(seed); np.random.seed(seed); random.seed(seed)
    model = Autoencoder(values.shape[1])
    tensor = torch.as_tensor(values, dtype=torch.float32)
    optimizer = torch.optim.Adam(model.parameters(), lr=1e-3)
    loss_function = nn.MSELoss()
    history: list[float] = []
    model.train()
    for _ in range(epochs):
        optimizer.zero_grad()
        loss = loss_function(model(tensor), tensor)
        loss.backward(); optimizer.step()
        history.append(float(loss.detach()))
    return model, history


def reconstruction_scores(model: Autoencoder, values: np.ndarray) -> np.ndarray:
    model.eval()
    with torch.no_grad():
        tensor = torch.as_tensor(values, dtype=torch.float32)
        return torch.mean(torch.square(model(tensor) - tensor), dim=1).cpu().numpy()


def train_models(dataset_dir: Path, artifact_dir: Path, *, seed: int = 42, epochs: int = 100) -> dict:
    train_x, train_y, _ = load_split(dataset_dir, "train")
    validation_x, validation_y, _ = load_split(dataset_dir, "validation")
    test_x, test_y, _ = load_split(dataset_dir, "test")
    if np.any(train_y):
        raise ValueError("training data must contain normal rows only")
    scaler = StandardScaler().fit(train_x)
    train_scaled = scaler.transform(train_x); validation_scaled = scaler.transform(validation_x); test_scaled = scaler.transform(test_x)
    artifact_dir.mkdir(parents=True, exist_ok=True)

    started = time.perf_counter()
    isolation = IsolationForest(n_estimators=200, contamination="auto", random_state=seed, n_jobs=1).fit(train_scaled)
    isolation_train_ms = (time.perf_counter() - started) * 1000
    isolation_validation = -isolation.decision_function(validation_scaled)
    isolation_threshold, isolation_validation_metrics = select_threshold(isolation_validation, validation_y)
    isolation_test = -isolation.decision_function(test_scaled)
    isolation_test_metrics = metrics(isolation_test, test_y, isolation_threshold)
    joblib.dump({"scaler": scaler, "model": isolation}, artifact_dir / "isolation_forest.joblib")

    started = time.perf_counter()
    autoencoder, history = train_autoencoder(train_scaled, seed, epochs)
    autoencoder_train_ms = (time.perf_counter() - started) * 1000
    autoencoder_validation = reconstruction_scores(autoencoder, validation_scaled)
    autoencoder_threshold, autoencoder_validation_metrics = select_threshold(autoencoder_validation, validation_y)
    autoencoder_test = reconstruction_scores(autoencoder, test_scaled)
    autoencoder_test_metrics = metrics(autoencoder_test, test_y, autoencoder_threshold)
    torch.save({"input_size": train_scaled.shape[1], "state_dict": autoencoder.state_dict()}, artifact_dir / "autoencoder.pt")
    joblib.dump(scaler, artifact_dir / "scaler.joblib")

    metadata = {
        "feature_schema_version": FEATURE_SCHEMA_VERSION,
        "feature_names": list(FEATURE_NAMES), "seed": seed, "autoencoder_epochs": epochs,
        "models": {
            "isolation_forest": {"version": "iforest-v1", "threshold": isolation_threshold,
                "validation": asdict(isolation_validation_metrics), "test": asdict(isolation_test_metrics), "training_ms": isolation_train_ms},
            "autoencoder": {"version": "autoencoder-v1", "threshold": autoencoder_threshold,
                "validation": asdict(autoencoder_validation_metrics), "test": asdict(autoencoder_test_metrics),
                "training_ms": autoencoder_train_ms, "final_loss": history[-1]},
        },
    }
    (artifact_dir / "metadata.json").write_text(json.dumps(metadata, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    return metadata


def _read_jsonl(path: Path) -> list[dict]:
    with path.open(encoding="utf-8") as source:
        return [json.loads(line) for line in source if line.strip()]


def main() -> None:
    parser = argparse.ArgumentParser(description="Train and evaluate LogGuard anomaly models")
    parser.add_argument("--dataset", type=Path, required=True)
    parser.add_argument("--artifacts", type=Path, required=True)
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument("--epochs", type=int, default=100)
    args = parser.parse_args()
    print(json.dumps(train_models(args.dataset, args.artifacts, seed=args.seed, epochs=args.epochs), indent=2))


if __name__ == "__main__":
    main()

