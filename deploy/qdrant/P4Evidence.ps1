#Requires -Version 7.2
function Write-P4Json($Value, [string]$Path) {
    $temp = "$Path.$([guid]::NewGuid().ToString('N')).tmp"
    try {
        $Value | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath $temp -Encoding utf8
        [IO.File]::Move($temp, [IO.Path]::GetFullPath($Path), $true)
    } finally {
        if (Test-Path -LiteralPath $temp) { Remove-Item -LiteralPath $temp -Force }
    }
}

function Get-P4Snapshot([string]$RuntimeDir, [string]$Collection, [datetimeoffset]$Now) {
    $dir = Join-Path $RuntimeDir 'snapshots-export'
    $snapshot = Get-ChildItem -LiteralPath $dir -Filter "$Collection-*.snapshot" -File -ErrorAction Stop |
        Sort-Object LastWriteTimeUtc -Descending | Select-Object -First 1
    if (!$snapshot) { throw 'Missing exported snapshot' }
    $name = $snapshot.Name
    $manifest = Get-Content -LiteralPath "$dir/snapshot-$name.manifest.json" -Raw -ErrorAction Stop |
        ConvertFrom-Json -ErrorAction Stop
    if ($manifest.collection -cne $Collection -or $manifest.snapshot -cne $name -or
        $manifest.encrypted -isnot [bool] -or !$manifest.encrypted -or $manifest.encryptedSnapshot -cne "$name.qqbak" -or
        [long]$manifest.points -le 0 -or !$manifest.createdAt) { throw 'Invalid snapshot manifest' }
    $created = [datetimeoffset]$manifest.createdAt
    $attempt = Join-Path $RuntimeDir "snapshot-attempt-$Collection.txt"
    if (Test-Path -LiteralPath $attempt) {
        $started = [datetimeoffset]::Parse((Get-Content -LiteralPath $attempt -Raw).Trim())
        if ($created -lt $started) { throw 'Latest snapshot attempt has no completed export' }
    }
    $age = ($Now - $snapshot.LastWriteTimeUtc).TotalHours
    if ($age -lt 0 -or $age -gt 36 -or $created -gt $Now -or ($Now - $created).TotalHours -gt 36) {
        throw 'Snapshot stale or future dated'
    }
    $encrypted = Get-Item -LiteralPath "$($snapshot.FullName).qqbak" -ErrorAction Stop
    if ($snapshot.Length -le 0 -or $snapshot.Length -ne $manifest.bytes -or $encrypted.Length -ne $manifest.encryptedBytes -or
        (Get-FileHash -LiteralPath $snapshot.FullName).Hash -ne $manifest.sha256 -or
        (Get-FileHash -LiteralPath $encrypted.FullName).Hash -ne $manifest.encryptedSha256) {
        throw 'Snapshot size or SHA-256 mismatch'
    }
    return [pscustomobject]@{ name = $name; age = [math]::Round($age, 3); points = $manifest.points }
}

function Test-P4Sample($Sample, [string]$Collection) {
    if ($Sample.healthy -isnot [bool] -or !$Sample.healthy -or
        $Sample.qdrantHealthy -isnot [bool] -or !$Sample.qdrantHealthy -or
        $Sample.errors -isnot [array] -or $Sample.errors.Count -ne 0 -or
        !$Sample.latestSnapshot -or !$Sample.latestSnapshot.StartsWith("$Collection-") -or
        $Sample.snapshotAgeHours -isnot [ValueType] -or $Sample.snapshotAgeHours -is [bool] -or
        $Sample.snapshotAgeHours -lt 0 -or $Sample.snapshotAgeHours -gt 36) { return $false }
    foreach ($key in 'mysqlCount','qdrantCount','drift','syncBacklog','syncFailed','staleEmbeddings') {
        if ($Sample.$key -isnot [long] -and $Sample.$key -isnot [int]) { return $false }
    }
    if (($null -ne $Sample.aliasTarget -and $Sample.aliasTarget -cne $Collection) -or
        ($null -ne $Sample.modelMismatch -and $Sample.modelMismatch -ne 0)) { return $false }
    return $Sample.mysqlCount -gt 0 -and $Sample.mysqlCount -eq $Sample.qdrantCount -and
        $Sample.drift -eq 0 -and $Sample.syncBacklog -eq 0 -and $Sample.syncFailed -eq 0 -and $Sample.staleEmbeddings -eq 0
}

function Get-P4Window {
    param([string]$EvidenceDir, [datetimeoffset]$Cutover, [datetimeoffset]$Now,
        [ValidateRange(14,365)][int]$RequiredDays, [string]$Collection)
    # Dates are in the cutover marker's offset, independent of the machine running the audit.
    $today = $Now.ToOffset($Cutover.Offset).Date
    $first = $today.AddDays(1 - $RequiredDays)
    $daily = @{}
    $invalid = [Collections.Generic.List[string]]::new()
    $latest = $null
    $latestAt = $null
    foreach ($file in Get-ChildItem -LiteralPath $EvidenceDir -Filter 'stability-*.json' -File -ErrorAction Stop) {
        try {
            $sample = Get-Content -LiteralPath $file.FullName -Raw -ErrorAction Stop | ConvertFrom-Json -ErrorAction Stop
            if (!$sample.checkedAt -or $sample -is [array]) { throw 'No timestamp' }
            $time = ([datetimeoffset]$sample.checkedAt).ToOffset($Cutover.Offset)
            if ($time -gt $Now) { throw 'Future timestamp' }
            if ($time -lt $Cutover -or $time.Date -lt $first) { continue }
            $day = $time.ToString('yyyy-MM-dd')
            $ok = Test-P4Sample $sample $Collection
            # A successful manual retry cannot erase a failed observation on the same day.
            $daily[$day] = $ok -and $daily[$day] -ne $false
            if (!$latestAt -or $time -ge $latestAt) { $latestAt = $time; $latest = $sample }
        } catch {
            # Corrupt files within the window must not be silently discarded.
            if ($file.Name -match '^stability-(\d{4}-\d\d-\d\d)-' -and $Matches[1] -lt $first.ToString('yyyy-MM-dd')) { continue }
            $invalid.Add($file.Name)
        }
    }
    $missing = @()
    $failed = @()
    $consecutive = 0
    for ($d = $first; $d -le $today; $d = $d.AddDays(1)) {
        if ($d -lt $Cutover.Date) { continue }
        $key = $d.ToString('yyyy-MM-dd')
        if (!$daily.ContainsKey($key)) { $missing += $key; $consecutive = 0 }
        elseif (!$daily[$key]) { $failed += $key; $consecutive = 0 }
        else { $consecutive++ }
    }

    $blockers = [Collections.Generic.List[string]]::new()
    $elapsed = [math]::Floor(($Now - $Cutover).TotalDays)
    if ($elapsed -lt $RequiredDays) { $blockers.Add("Elapsed days $elapsed < $RequiredDays") }
    if ($consecutive -lt $RequiredDays) { $blockers.Add("Consecutive healthy days $consecutive < $RequiredDays") }
    if ($missing.Count) { $blockers.Add("Missing evidence: $($missing -join ', ')") }
    if ($failed.Count) { $blockers.Add("Unhealthy evidence: $($failed -join ', ')") }
    if ($invalid.Count) { $blockers.Add("Invalid or future records: $($invalid.Count)") }
    if (!$latest -or !(Test-P4Sample $latest $Collection)) { $blockers.Add('Latest evidence missing or unhealthy') }
    if ($latestAt -and ($Now - $latestAt).TotalHours -gt 2) { $blockers.Add('Latest evidence older than two hours') }
    return [ordered]@{
        checkedAt = $Now.ToString('o'); cutoverAt = $Cutover.ToString('o')
        earliestEligibleDate = $Cutover.AddDays($RequiredDays).ToString('o')
        elapsedDays = $elapsed; requiredDays = $RequiredDays; healthyEvidenceDays = $consecutive
        missingDays = $missing; unhealthyDays = $failed; invalidFiles = @($invalid)
        latestEvidenceAt = if ($latestAt) { $latestAt.ToString('o') }
        latestEvidenceAgeHours = if ($latestAt) { [math]::Round(($Now - $latestAt).TotalHours, 3) }
        latestSnapshot = $latest.latestSnapshot; latestSnapshotAgeHours = $latest.snapshotAgeHours
        latest = $latest; readyForP4 = $blockers.Count -eq 0; blockers = @($blockers)
    }
}
