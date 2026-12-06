from __future__ import annotations

import hashlib
import json
import os
import time
from datetime import datetime
from pathlib import Path

import joblib
import numpy as np
import torch
from fastapi import FastAPI, HTTPException
from pydantic import BaseModel, ConfigDict, Field, field_validator

from . import FEATURE_SCHEMA_VERSION
from .schema import FEATURE_NAMES, parse_utc
from .training import Autoencoder, reconstruction_scores


class FeatureVector(BaseModel):
    model_config = ConfigDict(extra="forbid")
    request_count: float = Field(ge=0)
    rate_2xx: float = Field(ge=0, le=1)
    rate_4xx: float = Field(ge=0, le=1)
    rate_5xx: float = Field(ge=0, le=1)
    duration_mean_ms: float = Field(ge=0)
    duration_p50_ms: float = Field(ge=0)
    duration_p95_ms: float = Field(ge=0)
    duration_p99_ms: float = Field(ge=0)
    unique_path_count: float = Field(ge=0)
    collector_lag_seconds: float = Field(ge=0)
    missing_rate: float = Field(ge=0, le=1)

    @field_validator("rate_5xx")
    @classmethod
    def rates_must_be_consistent(cls, value: float, info):
        values = info.data
        if all(name in values for name in ("rate_2xx", "rate_4xx")) and values["rate_2xx"] + values["rate_4xx"] + value > 1.000001:
            raise ValueError("status rates must not sum above one")
        return value


class InferenceRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    schema_version: str
    site_id: str
    bucket_start: str
    bucket_seconds: int = Field(ge=10, le=60)
    features: FeatureVector

    @field_validator("schema_version")
    @classmethod
    def schema_is_supported(cls, value: str):
        if value != FEATURE_SCHEMA_VERSION:
            raise ValueError(f"unsupported schema: {value}")
        return value

    @field_validator("bucket_start")
    @classmethod
    def timestamp_is_utc(cls, value: str):
        parse_utc(value)
        return value

    @field_validator("bucket_seconds")
    @classmethod
    def resolution_is_supported(cls, value: int):
        if value not in (10, 60):
            raise ValueError("bucket_seconds must be 10 or 60")
        return value


class ModelRegistry:
    def __init__(self, artifact_dir: Path):
        self.artifact_dir = artifact_dir
        self.metadata: dict | None = None
        self.isolation_bundle = None
        self.scaler = None
        self.autoencoder = None

    @property
    def ready(self) -> bool:
        return self.metadata is not None

    def load(self) -> None:
        metadata_path = self.artifact_dir / "metadata.json"
        if not metadata_path.exists():
            raise FileNotFoundError(f"missing model metadata: {metadata_path}")
        metadata = json.loads(metadata_path.read_text(encoding="utf-8"))
        if metadata["feature_schema_version"] != FEATURE_SCHEMA_VERSION or metadata["feature_names"] != list(FEATURE_NAMES):
            raise ValueError("artifact feature schema mismatch")
        isolation_bundle = joblib.load(self.artifact_dir / "isolation_forest.joblib")
        scaler = joblib.load(self.artifact_dir / "scaler.joblib")
        checkpoint = torch.load(self.artifact_dir / "autoencoder.pt", map_location="cpu", weights_only=True)
        autoencoder = Autoencoder(checkpoint["input_size"])
        autoencoder.load_state_dict(checkpoint["state_dict"]); autoencoder.eval()
        self.metadata = metadata; self.isolation_bundle = isolation_bundle
        self.scaler = scaler; self.autoencoder = autoencoder

    def predict(self, features: FeatureVector) -> list[dict]:
        if not self.ready:
            raise RuntimeError("models are not loaded")
        values = np.asarray([[getattr(features, name) for name in FEATURE_NAMES]], dtype=np.float32)
        snapshot_hash = hashlib.sha256(json.dumps(features.model_dump(), sort_keys=True, separators=(",", ":")).encode()).hexdigest()
        results = []
        started = time.perf_counter()
        isolation_score = float(-self.isolation_bundle["model"].decision_function(self.isolation_bundle["scaler"].transform(values))[0])
        results.append(self._result("isolation_forest", isolation_score, started, snapshot_hash))
        started = time.perf_counter()
        autoencoder_score = float(reconstruction_scores(self.autoencoder, self.scaler.transform(values))[0])
        results.append(self._result("autoencoder", autoencoder_score, started, snapshot_hash))
        return results

    def _result(self, key: str, score: float, started: float, snapshot_hash: str) -> dict:
        model = self.metadata["models"][key]
        threshold = float(model["threshold"])
        return {"model": key, "model_version": model["version"], "anomaly_score": score,
                "threshold": threshold, "is_anomaly": score >= threshold,
                "latency_ms": (time.perf_counter() - started) * 1000,
                "feature_snapshot_hash": snapshot_hash}


def create_app(artifact_dir: Path | None = None) -> FastAPI:
    registry = ModelRegistry(artifact_dir or Path(os.getenv("MODEL_ARTIFACT_DIR", "/artifacts")))
    try:
        registry.load()
    except FileNotFoundError:
        pass
    app = FastAPI(title="LogGuard AI", version="0.1.0")
    app.state.registry = registry

    @app.get("/health")
    def health():
        return {"status": "ready" if registry.ready else "not_ready", "models_loaded": registry.ready}

    @app.post("/v1/inference")
    def inference(request: InferenceRequest):
        if not registry.ready:
            raise HTTPException(status_code=503, detail="model artifacts are not loaded")
        return {"schema_version": FEATURE_SCHEMA_VERSION, "site_id": request.site_id,
                "bucket_start": request.bucket_start, "results": registry.predict(request.features)}

    return app


app = create_app()

