#Requires -Version 7.5
[CmdletBinding()]
param(
    [ValidateSet('all','observe','profile','neighbors','probe','forced','ordered')][string]$Mode = 'all',
    [string]$Python = (Join-Path $PSScriptRoot '../../qdrant-runtime/.venv/Scripts/python.exe')
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot/..").Path
$run = "$(Get-Date -Format 'yyyyMMdd-HHmmss')-$Mode"
$out = (New-Item -ItemType Directory -Path "$PSScriptRoot/runs/$run").FullName
$cpu = Get-CimInstance Win32_Processor | Select-Object -First 1
$os = Get-CimInstance Win32_OperatingSystem
$mysql = Get-Process -Id (Get-NetTCPConnection -State Listen -LocalPort 3306 | Select-Object -First 1).OwningProcess
if ($mysql.Name -ne 'mysqld') { throw 'Expected a local MySQL server on 3306' }
$cat = [Diagnostics.PerformanceCounterCategory]::new('Process')
$instance = $cat.GetInstanceNames() | Where-Object {
    $_ -like 'mysqld*' -and [Diagnostics.PerformanceCounter]::new('Process','ID Process',$_).RawValue -eq $mysql.Id
} | Select-Object -First 1
if (!$instance) { throw 'MySQL performance counter instance unavailable' }
$api = Get-Process -Id (Get-NetTCPConnection -State Listen -LocalPort 8081 | Select-Object -First 1).OwningProcess
$jar = Get-Item -LiteralPath "$root/backend/target/qq-ai-assistant-1.0-SNAPSHOT.jar"
$src = "$root/backend/src/main/java/com/qqai"
[ordered]@{
    run = $run; capturedAt = [datetimeoffset]::Now.ToString('o')
    git = (git -C $root rev-parse HEAD); status = @(git -C $root status --short --untracked-files=normal)
    cpu = $cpu.Name; physicalCores = $cpu.NumberOfCores; logicalCPUs = $cpu.NumberOfLogicalProcessors
    os = $os.Caption; osVersion = $os.Version; ramMiB = [math]::Round($os.TotalVisibleMemorySize / 1024)
    pwsh = $PSVersionTable.PSVersion.ToString(); apiStart = $api.StartTime.ToString('o')
    apiRuntime = $api.FileVersion; mysqlStart = $mysql.StartTime
    jarMtime = $jar.LastWriteTime.ToString('o'); localJarSha256 = (Get-FileHash $jar).Hash
    sources = @(Get-FileHash "$src/service/RecentGroupStatsService.java","$src/kb/KbNeighborhoodExpander.java",
        "$src/repository/MessageRepository.java","$PSScriptRoot/*.py","$PSScriptRoot/run.ps1" | ForEach-Object {
        @{name=(Split-Path $_.Path -Leaf); sha256=$_.Hash}
    })
} | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath "$out/environment.json" -Encoding utf8
Write-Host "Run $run"
$tasks = if ($Mode -eq 'all') { 'observe','profile','neighbors','probe' } else { $Mode }
$stop = [Threading.ManualResetEventSlim]::new()
$job = Start-ThreadJob -ArgumentList $instance,$mysql.Id,$stop -ScriptBlock {
    param($inst,$expected,$stop)
    $counter = [Diagnostics.PerformanceCounter]::new('Process','ID Process',$inst)
    $cpu = [Diagnostics.PerformanceCounter]::new('Process','% Processor Time',$inst)
    $rss = [Diagnostics.PerformanceCounter]::new('Process','Working Set',$inst)
    do {
        if ($counter.RawValue -ne $expected) { throw 'MySQL process changed' }
        [pscustomobject]@{ts=[datetimeoffset]::UtcNow.ToUnixTimeMilliseconds(); cpu100ns=$cpu.RawValue; rss=$rss.RawValue}
    } until ($stop.Wait(100))
}
try {
  foreach ($task in $tasks) {
    $scriptFile = if ($task -in 'forced','ordered') { 'probe' } else { $task }
    & $Python -B "$PSScriptRoot/$scriptFile.py" $task | ForEach-Object {
        if ($_ -match '^OUT ([a-z0-9-]+\.json) (.+)$') {
            $matches[2] | ConvertFrom-Json -AsHashtable -DateKind String | ConvertTo-Json -Depth 12 |
                Set-Content -LiteralPath (Join-Path $out $matches[1]) -Encoding utf8
        } else {
            $_ | Add-Content -LiteralPath "$out/summary.txt" -Encoding utf8
            Write-Host $_
        }
    }
    if ($LASTEXITCODE) { throw "$task failed, check $out" }
  }
} finally {
    $stop.Set()
    $job | Receive-Job -Wait -AutoRemoveJob | Export-Csv -Path "$out/mysql.csv"
    $stop.Dispose()
}
& $Python -B "$PSScriptRoot/summarize.py" $out | Set-Content -LiteralPath "$out/metrics.json" -Encoding utf8
if ($LASTEXITCODE) { throw 'Unable to summarize run' }
