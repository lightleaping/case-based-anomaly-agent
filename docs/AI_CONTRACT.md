# LogGuard AI service contract v1

This contract is reserved now so aggregation and training use the same feature names.
Labels and injected-fault truth are never accepted by the inference endpoint.

`POST /v1/inference`

```json
{
  "schema_version": "metric-features/v1",
  "site_id": "00000000-0000-0000-0000-000000000001",
  "bucket_start": "2026-11-30T13:30:00Z",
  "bucket_seconds": 60,
  "features": {
    "request_count": 120,
    "rate_2xx": 0.96,
    "rate_4xx": 0.02,
    "rate_5xx": 0.02,
    "duration_mean_ms": 92.1,
    "duration_p50_ms": 45.0,
    "duration_p95_ms": 310.0,
    "duration_p99_ms": 520.0,
    "unique_path_count": 8,
    "collector_lag_seconds": 1.3,
    "missing_rate": 0.0
  }
}
```

The response contains one result per loaded model. Higher scores always mean more anomalous.

```json
{
  "schema_version": "metric-features/v1",
  "site_id": "00000000-0000-0000-0000-000000000001",
  "bucket_start": "2026-11-30T13:30:00Z",
  "results": [{
    "model": "isolation_forest",
    "model_version": "iforest-v1",
    "anomaly_score": 0.18,
    "threshold": 0.12,
    "is_anomaly": true,
    "latency_ms": 2.1,
    "feature_snapshot_hash": "sha256-hex"
  }]
}
```

The service returns `503` until compatible metadata and both model artifacts are loaded.
Unknown input fields—including labels or injected-fault truth—are rejected.

