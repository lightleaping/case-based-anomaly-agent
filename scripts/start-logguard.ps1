$ErrorActionPreference = "Stop"
$projectRoot = Split-Path -Parent $PSScriptRoot
Set-Location -LiteralPath $projectRoot

if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    throw "Docker 명령을 찾지 못했습니다. Docker Desktop을 설치하고 실행한 뒤 다시 시도하세요."
}

docker info | Out-Null
if ($LASTEXITCODE -ne 0) {
    throw "Docker Desktop 엔진에 연결할 수 없습니다. Docker Desktop이 완전히 시작됐는지 확인하세요."
}

if (-not (Test-Path -LiteralPath ".env")) {
    Copy-Item -LiteralPath ".env.example" -Destination ".env"
    Write-Host ".env 파일을 기본 개발 설정으로 만들었습니다."
}

docker compose -p logguard config --quiet
if ($LASTEXITCODE -ne 0) { throw "compose.yaml 또는 .env 설정이 올바르지 않습니다." }

docker compose -p logguard up -d --build
if ($LASTEXITCODE -ne 0) { throw "Docker 서비스 시작에 실패했습니다." }

Write-Host ""
Write-Host "LogGuard가 시작됐습니다."
Write-Host "  분석 화면: http://localhost:3000"
Write-Host "  테스트 쇼핑몰: http://localhost:8081"
Write-Host "  AI 상태: http://localhost:8000/health"
Write-Host ""
Write-Host "최초 빌드 후 화면이 열릴 때까지 약 1~2분 걸릴 수 있습니다."

