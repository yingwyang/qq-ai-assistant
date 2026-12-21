# Compare the exact SQL packaged for Flyway with the reviewed candidate sources.
function Test-P4Artifact {
    param([string]$RepoRoot, [string]$Jar, [string]$ExtractDir)
    $source = Join-Path $RepoRoot 'backend/src/main/resources/db/migration'
    $v10 = 'V10__retire_message_embedding_vector.sql'
    $expected = (Get-Content -LiteralPath (Join-Path $source $v10) -Raw) -replace '(?m)^\s*--[^\r\n]*', ''
    if ($expected -notmatch '^\s*ALTER\s+TABLE\s+message_embedding\s+DROP\s+COLUMN\s+vector\s*;\s*$') {
        throw 'Unexpected V10 migration content'
    }
    $archive = [IO.Compression.ZipFile]::OpenRead($Jar)
    try {
        $migrations = @($archive.Entries | Where-Object FullName -like 'BOOT-INF/classes/db/migration/*.sql')
        $versions = @($migrations | ForEach-Object { ($_.Name -split '__')[0] } | Sort-Object -Unique)
        if ($migrations.Count -ne 10 -or $versions.Count -ne 10) {
            throw 'Expected V1 through V10 in the candidate jar'
        }
        foreach ($entry in $migrations) {
            if ($entry.FullName -cne "BOOT-INF/classes/db/migration/$($entry.Name)" -or $entry.Name -notmatch '^V([1-9]|10)__\w+\.sql$') {
                throw 'Unexpected migration path in jar'
            }
            $stream = $entry.Open()
            try { $actual = (Get-FileHash -InputStream $stream -Algorithm SHA256).Hash }
            finally { $stream.Dispose() }
            if ($actual -ne (Get-FileHash -LiteralPath (Join-Path $source $entry.Name) -Algorithm SHA256).Hash) {
                throw "Packaged migration differs from source: $($entry.Name)"
            }
        }
        if ($migrations.Name -cnotcontains $v10) { throw 'Candidate jar lacks V10' }
        if ($ExtractDir) {
            $sqlDir = New-Item -ItemType Directory -Path (Join-Path $ExtractDir 'sql')
            foreach ($entry in $migrations) {
                [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, (Join-Path $sqlDir.FullName $entry.Name))
            }
            foreach ($entry in $archive.Entries) {
                if ($entry.FullName -cmatch '^BOOT-INF/lib/(flyway-|mysql-connector-j-|jackson-|gson-)[\w.-]+\.jar$') {
                    [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, (Join-Path $ExtractDir $entry.Name))
                }
            }
        }
        return (Get-FileHash -LiteralPath $Jar -Algorithm SHA256).Hash
    } finally { $archive.Dispose() }
}

function Assert-P4Drill($Report, [string]$JarHash) {
    if ($JarHash -notmatch '^[0-9a-f]{64}$' -or $Report.jarSha256 -ne $JarHash) {
        throw 'Drill jar differs from candidate. Repeat the isolated drill.'
    }
    foreach ($flag in 'success','cleanup','backupVerified','flywayValidated') {
        if ($Report.$flag -isnot [bool] -or !$Report.$flag) { throw "Drill did not confirm $flag" }
    }
    if ($Report.stage -ne 'complete' -or [long]$Report.before.rows -le 0 -or
        $Report.before.vectorColumns -ne 1 -or $Report.before.flywayV10 -ne 0 -or
        $Report.after.vectorColumns -ne 0 -or $Report.after.flywayV10 -ne 1 -or
        $Report.rollback.vectorColumns -ne 1 -or $Report.rollback.flywayV10 -ne 0 -or
        !$Report.before.tableChecksum -or $Report.before.tableChecksum -ne $Report.rollback.tableChecksum -or
        $Report.before.metadataDigest -notmatch '^[a-f0-9]{64}$' -or !$Report.checkedAt -or
        [datetimeoffset]$Report.checkedAt -gt [datetimeoffset]::Now) {
        throw 'Incomplete Flyway replay or rollback'
    }
    foreach ($field in 'rows','textChars','metadataDigest') {
        if ($null -eq $Report.before.$field -or $Report.before.$field -ne $Report.after.$field -or
            $Report.before.$field -ne $Report.rollback.$field) { throw "Drill mismatch: $field" }
    }
}
