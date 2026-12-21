[CmdletBinding()]
param(
    [string]$RuntimeDir = 'D:\ai\Documents\qq-web\qdrant-runtime',
    [string]$RepoRoot = ''
)

$ErrorActionPreference = 'Stop'
$dockerExe = 'C:\Program Files\Docker\Docker\resources\bin\docker.exe'
if (-not (Test-Path -LiteralPath $dockerExe)) { $dockerExe = (Get-Command docker.exe -ErrorAction Stop).Source }

try {
    $response = Invoke-WebRequest 'http://127.0.0.1:6333/healthz' -UseBasicParsing -TimeoutSec 5
    if ($response.StatusCode -eq 200) { Write-Output 'Qdrant already healthy'; exit 0 }
} catch { }

& $dockerExe info --format '{{.ServerVersion}}' 2>$null | Out-Null
if ($LASTEXITCODE -ne 0) {
    & $dockerExe desktop start --timeout 180
    if ($LASTEXITCODE -ne 0) { throw 'Docker Desktop failed to start' }
}

$deadline = (Get-Date).AddSeconds(120)
do {
    Start-Sleep -Seconds 3
    try {
        $response = Invoke-WebRequest 'http://127.0.0.1:6333/healthz' -UseBasicParsing -TimeoutSec 5
    } catch {
        $response = $null
    }
} while (($null -eq $response -or $response.StatusCode -ne 200) -and (Get-Date) -lt $deadline)
if ($null -eq $response -or $response.StatusCode -ne 200) {
    throw 'Qdrant container did not recover'
}
Write-Output 'Docker Desktop and Qdrant are healthy'
