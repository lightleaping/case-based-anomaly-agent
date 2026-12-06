# GAIA 외부 특징 변환 계약

## 적용 범위

LogGuard는 CloudWise OpenSource GAIA 저장소의 `Companion_Data/metric_detection.zip`만 외부 평가에 사용한다. 전체 저장소는 GitHub 메타데이터 기준 약 7.8GB이므로 재현 시간과 저장공간을 고려해 12.8MB 압축 부분집합을 선택했다. 원본 커밋은 `238a9e24ae0b69e7e05dff112652a3fa62db88fd`, 압축 SHA-256은 `76b63dcc0e43ee87bf52a884c652f8106365b4e27807569dd4dde1c8a2e02016`이다.

README에는 Apache 2.0이라고 적혀 있지만 저장소의 실제 LICENSE 본문과 GitHub 라이선스 메타데이터는 GPL-2.0이다. 따라서 본 프로젝트는 보수적으로 GPL-2.0으로 취급하고 원본을 재배포하지 않는다. manifest에 출처와 체크섬만 기록한다.

## 선택 기준

다섯 유형을 사용한다.

- changepoint data
- concept drift data
- low signal to noise ratio data
- periodic data
- staircase data

각 유형의 정렬된 파일 목록에서 시간축 전체를 대표하도록 최대 8개 파일을 균등 선택한다. 각 파일에서는 라벨을 보지 않고 전체 시간축에서 2,000개 행을 균등 선택한다. linear data와 partially stationary data는 처리 시간 제한 때문에 제외한다.

## external features v1

특징은 `value`, `delta`, `rolling_mean`, `rolling_std`, `rolling_zscore`, `slope_5`, `interval_seconds`, `hour_sin`, `hour_cos` 순서다. 타임스탬프는 UTC ISO 8601로 정규화한다. 잘못된 행은 0으로 채우지 않고 제외 건수를 품질 보고서에 기록한다.

`feature_rows(points)` 함수는 값과 시각만 받고 라벨을 받을 수 없다. 특징 CSV와 truth CSV는 별도 파일이다. 각 독립 시계열을 시간 순서대로 60% 학습, 20% 검증, 20% 테스트로 나눈다. 모델 학습에는 학습 구간의 정상 행만 사용하고 임계값은 검증 구간에서만 선택한다.

## 재현 명령

```powershell
$env:PYTHONPATH = 'apps/ai/src'
.\.venv\Scripts\python.exe -m logguard_ai.gaia_adapter `
  --source external/gaia/raw/metric_detection/metric_detection `
  --source-zip external/gaia/raw/metric_detection.zip `
  --output artifacts/experiments/gaia-v1 --epochs 40
```

외부 단변량 KPI와 내부 웹 로그 다변량 특징은 같은 의미 공간이 아니다. 외부 결과는 일반화 검증이 아니라 분포 차이에 대한 스트레스 평가로 해석한다.
