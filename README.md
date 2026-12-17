# LogGuard

**웹 서비스에 이상 징후가 나타나면 운영자가 관련 로그를 확인하고 원인을 조사해 보고서로 남길 수 있습니다.**

5인 졸업 프로젝트에서 팀장을 맡아 AI Agent와 백엔드를 개발했습니다. 마지막 단계에서는 흩어져 있던 탐지 결과와 로그, 조치 내역을 사건별로 묶고 조사 화면과 보고서 기능을 통합했습니다.

## 장애 원인을 어떻게 검증하나요?

| 운영자가 확인할 내용 | 구현과 테스트 |
| --- | --- |
| AI에 전달한 기록 | 최초 감지 5분 전부터 마지막 감지 5분 후까지 조회합니다. 서버 오류를 우선하고 응답 시간이 긴 순으로 최대 20건을 [선별합니다](https://github.com/lightleaping/case-based-anomaly-agent/blob/6d724e8a149be67b37818d42de399b0c7a0f08c8/apps/api/src/main/kotlin/dev/logguard/api/GenerativeAnalysis.kt#L128). |
| 근거가 부족한 답변 | [서버가 인용 ID를 대조](https://github.com/lightleaping/case-based-anomaly-agent/blob/6d724e8a149be67b37818d42de399b0c7a0f08c8/apps/api/src/main/kotlin/dev/logguard/api/GenerativeAnalysis.kt#L36)하고 검증에 실패하면 한 번 더 분석합니다. [없는 ID와 단정적인 진단을 거부하는 테스트](https://github.com/lightleaping/case-based-anomaly-agent/blob/6d724e8a149be67b37818d42de399b0c7a0f08c8/apps/api/src/test/kotlin/dev/logguard/api/GenerativeOutputValidatorTest.kt) |
| 보고서 작성 당시의 판단 | 이후에 조사 메모가 바뀌어도 당시 기록을 확인할 수 있도록 [보고서 버전별로 보존합니다](https://github.com/lightleaping/case-based-anomaly-agent/blob/6d724e8a149be67b37818d42de399b0c7a0f08c8/apps/api/src/main/kotlin/dev/logguard/api/IncidentReport.kt). [원본 변경 후 보존 테스트](https://github.com/lightleaping/case-based-anomaly-agent/blob/6d724e8a149be67b37818d42de399b0c7a0f08c8/apps/api/src/test/kotlin/dev/logguard/api/IncidentReportSnapshotFactoryTest.kt) |

[로그 수집부터 집계·탐지·사건·보고서까지 확인하는 통합 테스트](https://github.com/lightleaping/case-based-anomaly-agent/blob/6d724e8a149be67b37818d42de399b0c7a0f08c8/apps/api/src/test/kotlin/dev/logguard/api/VerticalSlicePostgresTest.kt) · [제품 화면](#제품-화면) · [로컬 실행과 검증](#구조)

## 발견부터 보고서까지 하나의 흐름으로 만들었습니다

```text
Kotlin 테스트 쇼핑몰
→ Nginx JSON 로그
→ 수집기와 PostgreSQL 저장
→ 10초·1분 지표 집계
→ 규칙·Isolation Forest·Autoencoder 탐지
→ 신호를 사건 단위로 구성
→ 근거 로그와 생성형 AI 분석 확인
→ 상태·메모·오탐 기록
→ 버전 보고서 생성·인쇄
```

운영자가 숫자를 보는 데서 끝나지 않고, 이상 징후를 발견한 뒤 관련 로그를 확인하고 판단을 남기는 것까지를 핵심 행동으로 정의했습니다.

## 제품 화면

| 운영 현황과 핵심 지표 | 사건별 탐지 근거와 조사 | 버전이 고정된 사건 보고서 |
|---|---|---|
| ![요청량, 5xx 오류율과 p95 지연을 확인하는 LogGuard 운영 현황](docs/images/logguard-dashboard.png) | ![AI 이상 징후와 탐지 근거를 확인하고 상태를 관리하는 사건 상세](docs/images/logguard-incident.png) | ![탐지 근거와 대표 로그를 담은 사건 보고서](docs/images/logguard-report.png) |

## 주요 설계 결정

| 판단 | 구현 |
|---|---|
| 한 번의 이상 점수보다 사건의 맥락이 중요하다 | 가까운 시간의 관련 신호를 사건으로 묶고 최초·최근 감지 시각과 근거 수를 함께 관리 |
| AI 결과는 운영자가 검증할 수 있어야 한다 | 모델명·버전·점수·임계값·특징 스냅샷과 관련 로그를 저장해 판정 근거를 역추적 |
| 생성형 AI가 원인을 확정해서는 안 된다 | 결과를 원인 후보와 점검 항목으로 제한하고, 실제 로그·근거 ID와 일치하는 출력만 저장 |
| 조사 기록은 이후에도 재현돼야 한다 | 상태 변경, 메모, 오탐과 이력을 보존하고 보고서를 불변 스냅샷으로 버전 관리 |
| 장애 상황도 반복 검증할 수 있어야 한다 | 고정 seed의 정상·500 오류·지연·트래픽 변화 시나리오와 개발 전용 장애 제어 구성 |

## 기술 선택 이유

| 기술 | 선택 이유 |
|---|---|
| Kotlin + Spring Boot | 로그 계약 검증, 집계 조정, 탐지 신호·사건·조사·보고서의 일관된 관리 |
| Python + FastAPI | Isolation Forest·Autoencoder 학습과 추론을 제품 서버와 독립적으로 반복 검증 |
| Next.js + TypeScript | 운영 현황, 사건 조사, 로그 탐색과 인쇄 화면을 하나의 사용자 흐름으로 구성 |
| PostgreSQL | 원본 로그부터 모델 결과, 사건 이력과 보고서 스냅샷까지 추적 가능한 관계로 저장 |
| Nginx + Docker Compose | 실제 HTTP 접근 로그를 구조화하고 전체 서비스를 동일한 환경에서 재현 |

- Python AI 테스트 **10개 통과**
- 정상 요청, 500 오류, 응답 지연이 탐지·사건·보고서에 반영되는 흐름 검증
- 컨테이너 재시작 후 복구, 사건 상태·메모·관련 로그 이동과 보고서 스냅샷 검증

## 구조

```text
apps/
  api/        Kotlin 운영 API·집계·탐지·사건·보고서 관리
  shop/       장애를 재현할 수 있는 Kotlin 테스트 쇼핑몰
  collector/  Nginx JSON 로그 수집과 재전송
  loadgen/    고정 seed 정상·장애 트래픽 생성
  ai/         Python 모델 학습·평가·FastAPI 추론
  web/        Next.js 운영 현황·로그·사건·보고서 UI
db/           PostgreSQL 마이그레이션
infra/        Nginx 설정
scripts/      실행 환경 설정과 최종 검증
docs/         계약·요구사항·테스트 시나리오와 제품 화면
```

<details>
<summary><strong>로컬 실행과 검증</strong></summary>

```powershell
# 전체 서비스 실행
Copy-Item .env.example .env
docker compose -p logguard up --build

# Kotlin
./gradlew.bat test --no-daemon

# Python AI
$env:PYTHONPATH = 'apps/ai/src'
python -m pytest apps/ai/tests -q

# Web
npm --prefix apps/web install
npm --prefix apps/web run build
```

- 운영 화면: http://localhost:3000
- 테스트 쇼핑몰: http://localhost:8081
- API 상태: http://localhost:8080/actuator/health

</details>
