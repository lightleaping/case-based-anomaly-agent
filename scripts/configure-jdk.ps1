param([switch]$PersistForCurrentUser)

$candidates = @(
    $env:JAVA_HOME,
    "C:\Program Files\Android\Android Studio\jbr"
)

$registryRoots = @(
    "HKLM:\SOFTWARE\JavaSoft\JDK",
    "HKLM:\SOFTWARE\WOW6432Node\JavaSoft\JDK"
)
foreach ($root in $registryRoots) {
    if (Test-Path $root) {
        Get-ChildItem $root -ErrorAction SilentlyContinue | ForEach-Object {
            $candidates += (Get-ItemProperty $_.PSPath -ErrorAction SilentlyContinue).JavaHome
        }
    }
}

$jdk = $candidates | Where-Object {
    $_ -and (Test-Path (Join-Path $_ "bin\java.exe")) -and (Test-Path (Join-Path $_ "bin\javac.exe"))
} | Select-Object -First 1

if (-not $jdk) {
    throw "JDK를 찾지 못했습니다. Docker 실행에는 JDK가 필요 없으며, 로컬 Gradle 실행 시에만 JDK 21을 설치하세요."
}

$env:JAVA_HOME = $jdk
$env:Path = "$(Join-Path $jdk 'bin');$env:Path"

if ($PersistForCurrentUser) {
    [Environment]::SetEnvironmentVariable("JAVA_HOME", $jdk, "User")
    $userPath = [Environment]::GetEnvironmentVariable("Path", "User")
    $parts = @($userPath -split ";" | Where-Object {
        $_ -and $_ -notmatch "(?i)%JAVA_HOME%\\bin|Program Files\\Java\\jdk-|Eclipse Adoptium\\jdk-"
    })
    [Environment]::SetEnvironmentVariable("Path", (@("%JAVA_HOME%\bin") + $parts -join ";"), "User")
}

Write-Host "JAVA_HOME=$jdk"
& (Join-Path $jdk "bin\java.exe") -version
& (Join-Path $jdk "bin\javac.exe") -version

