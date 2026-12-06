# AI dataset contract

AI 입력 특징과 장애 정답은 별도 CSV에서 관리한다. 운영 추론 계약에는 정답 필드가 없으며,
학습 데이터 빌더만 평가 단계에서 두 파일을 `row_id`/`run_id`로 연결한다.

## 특징 CSV

필수 식별 열은 `row_id`, `run_id`, `bucket_start`다. 나머지 열은
`metric-features/v1`의 고정된 수치 특징이다. 모든 시각은 UTC 오프셋을 포함한다.

## 정답 CSV

열은 정확히 `run_id,label,fault_type`이며 `label`은 `normal` 또는 `anomaly`다.
한 실행 회차의 모든 구간은 동일 정답과 동일 분할을 사용한다.

## 분할 및 누출 방지

- 실행 시작 시각순으로 run을 정렬해 60%/20%/20%로 train/validation/test를 나눈다.
- 동일 `run_id`는 여러 분할에 존재할 수 없다.
- train 산출물에는 정상 run의 행만 기록한다.
- validation/test는 임계값 선택과 최종 평가 용도를 분리한다.
- 원본 파일 SHA-256, 특징 순서, 분할 run 목록, 행·라벨 수를 manifest에 기록한다.
- 최소 다섯 개의 독립 실행 회차가 없으면 데이터셋 생성을 거부한다.

## 실행

```powershell
$env:PYTHONPATH = 'apps/ai/src'
python -m logguard_ai.dataset --features data/features.csv --truth data/truth.csv --output data/dataset-v1
python -m logguard_ai.baseline --features data/dataset-v1/features/test.jsonl --truth data/dataset-v1/truth/test.jsonl
```

