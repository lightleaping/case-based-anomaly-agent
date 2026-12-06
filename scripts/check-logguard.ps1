$projectRoot = Split-Path -Parent $PSScriptRoot
$apiUrl = "http://localhost:8080"
$envFile = Join-Path $projectRoot ".env"
if (Test-Path -LiteralPath $envFile) {
    $configured = Get-Content -LiteralPath $envFile | Where-Object { $_ -match "^API_PUBLIC_URL=" } | Select-Object -First 1
    if ($configured) { $apiUrl = $configured.Substring($configured.IndexOf("=") + 1).Trim().TrimEnd("/") }
}

$targets = @(
    @{ Name = "분석 화면"; Url = "http://localhost:3000/" },
    @{ Name = "테스트 쇼핑몰"; Url = "http://localhost:8081/" },
    @{ Name = "API"; Url = "$apiUrl/actuator/health" },
    @{ Name = "AI"; Url = "http://localhost:8000/health" }
)

$failed = $false
foreach ($target in $targets) {
    try {
        $response = Invoke-WebRequest -UseBasicParsing -Uri $target.Url -TimeoutSec 10
        Write-Host ("[정상] {0} - HTTP {1}" -f $target.Name, $response.StatusCode)
    } catch {
        $failed = $true
        Write-Host ("[확인 필요] {0} - {1}" -f $target.Name, $_.Exception.Message)
    }
}

if ($failed) { exit 1 }

