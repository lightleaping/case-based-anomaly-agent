# LogGuard 전달본 실행 안내

## 권장 실행 환경

- Windows 10/11 또는 Docker Desktop을 실행할 수 있는 운영체제
- Docker Desktop 및 Docker Compose v2
- 최초 빌드에 필요한 인터넷 연결
- 권장 여유 공간 8GB 이상

Docker 실행에는 PC에 JDK, Python, Node.js, MySQL을 따로 설치할 필요가 없습니다. PostgreSQL도 컨테이너로 실행됩니다.

## 가장 쉬운 실행 방법

1. ZIP을 영문 경로에 압축 해제합니다. 예: `C:\logguard`
2. Docker Desktop을 실행하고 엔진 시작을 기다립니다.
3. `START_LOGGUARD.cmd`를 실행합니다.
4. 최초 빌드가 끝나면 다음 주소를 엽니다.
   - 분석 화면: <http://localhost:3000>
   - 테스트 쇼핑몰: <http://localhost:8081>
5. 상태 확인은 `CHECK_LOGGUARD.cmd`, 종료는 `STOP_LOGGUARD.cmd`를 실행합니다.

처음 실행할 때 `.env`가 없으면 `.env.example`에서 자동 생성됩니다. 생성형 AI 보조 분석을 사용하려면 `.env`에 별도 API 키를 넣어야 하며, 키가 없어도 규칙·Isolation Forest·Autoencoder 탐지는 동작합니다.

## 포트 충돌

기본 포트는 3000, 8000, 8080, 8081입니다. 8080이 사용 중이면 `.env`에서 다음 두 값을 함께 변경합니다.

```text
API_HOST_PORT=18080
API_PUBLIC_URL=http://localhost:18080
```

## JDK 경로

Docker 실행에는 JDK 경로 설정이 필요 없습니다. 로컬에서 Gradle 테스트나 부하 발생기를 실행할 때만 JDK 21이 필요합니다.

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\configure-jdk.ps1
.\gradlew.bat test --no-daemon
```

현재 사용자 계정의 `JAVA_HOME`까지 저장하려면 다음처럼 실행합니다.

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\configure-jdk.ps1 -PersistForCurrentUser
```

스크립트는 특정 PC 경로를 프로젝트에 저장하지 않고, 현재 PC에 실제로 존재하는 JDK를 찾습니다.

## 전달 전 주의

- 실제 API 키가 든 `.env`는 ZIP에 포함하지 않습니다.
- 실행에 필요한 학습 모델 파일은 `apps/ai/artifacts`에 포함돼 있습니다.
- 기존 PC의 Docker 데이터베이스 내용은 ZIP에 포함하지 않으므로 다른 PC에서는 새 데이터베이스로 시작합니다.
