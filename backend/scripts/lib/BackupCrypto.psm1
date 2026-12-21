Set-StrictMode -Version Latest

$script:Magic = 'QQBAK001'
$script:HeaderSize = 24
$script:HmacSize = 32
$script:BufferSize = 1MB

if (-not ('QqaiBackup.BoundedReadStream' -as [type])) {
    Add-Type -TypeDefinition @'
using System;
using System.IO;
using System.Security.Cryptography;

namespace QqaiBackup {
    public sealed class BoundedReadStream : Stream {
        private readonly Stream inner;
        private readonly bool leaveOpen;
        private long remaining;

        public BoundedReadStream(Stream inner, long length, bool leaveOpen = true) {
            this.inner = inner ?? throw new ArgumentNullException(nameof(inner));
            if (length < 0) throw new ArgumentOutOfRangeException(nameof(length));
            this.remaining = length;
            this.leaveOpen = leaveOpen;
        }

        public override bool CanRead => true;
        public override bool CanSeek => false;
        public override bool CanWrite => false;
        public override long Length => throw new NotSupportedException();
        public override long Position { get => throw new NotSupportedException(); set => throw new NotSupportedException(); }

        public override int Read(byte[] buffer, int offset, int count) {
            if (remaining <= 0) return 0;
            int wanted = (int)Math.Min((long)count, remaining);
            int read = inner.Read(buffer, offset, wanted);
            if (read > 0) remaining -= read;
            return read;
        }

        public override int Read(Span<byte> buffer) {
            if (remaining <= 0) return 0;
            int wanted = (int)Math.Min((long)buffer.Length, remaining);
            int read = inner.Read(buffer.Slice(0, wanted));
            if (read > 0) remaining -= read;
            return read;
        }

        public override void Flush() { }
        public override long Seek(long offset, SeekOrigin origin) => throw new NotSupportedException();
        public override void SetLength(long value) => throw new NotSupportedException();
        public override void Write(byte[] buffer, int offset, int count) => throw new NotSupportedException();

        protected override void Dispose(bool disposing) {
            if (disposing && !leaveOpen) inner.Dispose();
            base.Dispose(disposing);
        }
    }

    public static class CryptoUtil {
        public static bool FixedTimeEquals(byte[] left, byte[] right) {
            if (left == null || right == null || left.Length != right.Length) return false;
            return CryptographicOperations.FixedTimeEquals(left, right);
        }
    }
}
'@
}

function Resolve-BackupKeyBytes {
    param([Parameter(Mandatory)][string]$KeyFile)
    $path = [IO.Path]::GetFullPath($KeyFile)
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
        throw "Backup key file not found: $path"
    }
    $text = (Get-Content -LiteralPath $path -Raw).Trim()
    try { $bytes = [Convert]::FromBase64String($text) }
    catch { throw 'Backup key is not valid Base64' }
    if ($bytes.Length -ne 32) { throw "Backup key must be 32 bytes, actual=$($bytes.Length)" }
    return $bytes
}

function Get-QqaiBackupKeyFingerprint {
    param([Parameter(Mandatory)][string]$KeyFile)
    $key = Resolve-BackupKeyBytes $KeyFile
    $sha = [Security.Cryptography.SHA256]::HashData($key)
    return ([Convert]::ToHexString($sha))
}

function Set-RestrictedBackupKeyAcl {
    param([Parameter(Mandatory)][string]$Path, [switch]$Directory)
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent().Name
    if ($Directory) {
        $acl = [Security.AccessControl.DirectorySecurity]::new()
        $inherit = [Security.AccessControl.InheritanceFlags]'ContainerInherit, ObjectInherit'
    } else {
        $acl = [Security.AccessControl.FileSecurity]::new()
        $inherit = [Security.AccessControl.InheritanceFlags]::None
    }
    $acl.SetAccessRuleProtection($true, $false)
    foreach ($principal in @($identity, 'NT AUTHORITY\SYSTEM', 'BUILTIN\Administrators')) {
        $rule = [Security.AccessControl.FileSystemAccessRule]::new(
            $principal,
            [Security.AccessControl.FileSystemRights]::FullControl,
            $inherit,
            [Security.AccessControl.PropagationFlags]::None,
            [Security.AccessControl.AccessControlType]::Allow)
        $acl.AddAccessRule($rule)
    }
    Set-Acl -LiteralPath $Path -AclObject $acl
}

function New-QqaiBackupKey {
    param([Parameter(Mandatory)][string]$KeyFile, [switch]$Force)
    $path = [IO.Path]::GetFullPath($KeyFile)
    if ($path -match '(?i)\\backups(\\|$)') {
        throw 'Backup key must not be stored under a backups directory'
    }
    if ((Test-Path -LiteralPath $path) -and -not $Force) {
        throw "Backup key already exists: $path"
    }
    $parent = Split-Path -Parent $path
    New-Item -ItemType Directory -Path $parent -Force | Out-Null
    Set-RestrictedBackupKeyAcl -Path $parent -Directory

    $key = [Security.Cryptography.RandomNumberGenerator]::GetBytes(32)
    $text = [Convert]::ToBase64String($key) + "`n"
    [IO.File]::WriteAllText($path, $text, [Text.UTF8Encoding]::new($false))
    Set-RestrictedBackupKeyAcl -Path $path
    return [pscustomobject]@{
        keyFile = $path
        fingerprint = Get-QqaiBackupKeyFingerprint $path
        bytes = 32
    }
}

function Get-BackupSubKeys {
    param([byte[]]$RootKey)
    $mac = [Security.Cryptography.HMACSHA256]::new($RootKey)
    try {
        $encKey = $mac.ComputeHash([Text.Encoding]::UTF8.GetBytes('qqai-backup-enc-v1'))
        $macKey = $mac.ComputeHash([Text.Encoding]::UTF8.GetBytes('qqai-backup-mac-v1'))
    } finally { $mac.Dispose() }
    return @{ Enc = $encKey; Mac = $macKey }
}

function Get-StreamHmac {
    param([IO.Stream]$Stream, [long]$Length, [byte[]]$Key)
    $hmac = [Security.Cryptography.HMACSHA256]::new($Key)
    try {
        $buffer = New-Object byte[] $script:BufferSize
        [long]$remaining = $Length
        while ($remaining -gt 0) {
            $read = $Stream.Read($buffer, 0, [int][Math]::Min([long]$buffer.Length, [long]$remaining))
            if ($read -le 0) { throw 'Unexpected end of encrypted file while computing HMAC' }
            $null = $hmac.TransformBlock($buffer, 0, $read, $buffer, 0)
            $remaining -= $read
        }
        $null = $hmac.TransformFinalBlock([byte[]]::new(0), 0, 0)
        return $hmac.Hash
    } finally { $hmac.Dispose() }
}

function Test-QqaiBackupFile {
    param([Parameter(Mandatory)][string]$InputFile, [Parameter(Mandatory)][string]$KeyFile)
    $inputPath = [IO.Path]::GetFullPath($InputFile)
    $rootKey = Resolve-BackupKeyBytes $KeyFile
    $sub = Get-BackupSubKeys $rootKey
    $stream = [IO.File]::OpenRead($inputPath)
    try {
        if ($stream.Length -lt ($script:HeaderSize + $script:HmacSize)) { throw 'Encrypted file is too short' }
        $header = New-Object byte[] $script:HeaderSize
        $read = $stream.Read($header, 0, $header.Length)
        if ($read -ne $script:HeaderSize) { throw 'Encrypted file header is incomplete' }
        $magic = [Text.Encoding]::ASCII.GetString($header, 0, 8)
        if ($magic -ne $script:Magic) { throw "Unsupported backup format: $magic" }

        $authenticatedLength = $stream.Length - $script:HmacSize
        $stream.Position = 0
        [byte[]]$actualMac = Get-StreamHmac -Stream $stream -Length $authenticatedLength -Key $sub.Mac
        $expectedMac = New-Object byte[] $script:HmacSize
        $stream.Position = $authenticatedLength
        $null = $stream.Read($expectedMac, 0, $expectedMac.Length)
        $valid = [QqaiBackup.CryptoUtil]::FixedTimeEquals($actualMac, $expectedMac)
        return [pscustomobject]@{
            format = $script:Magic
            formatVersion = 1
            cipher = 'AES-256-CBC+HMAC-SHA256'
            ciphertextBytes = $authenticatedLength - $script:HeaderSize
            hmacValid = $valid
            keyFingerprint = Get-QqaiBackupKeyFingerprint $KeyFile
        }
    } finally { $stream.Dispose() }
}

function Protect-QqaiBackupFile {
    param(
        [Parameter(Mandatory)][string]$InputFile,
        [Parameter(Mandatory)][string]$OutputFile,
        [Parameter(Mandatory)][string]$KeyFile
    )
    $inputPath = [IO.Path]::GetFullPath($InputFile)
    $outputPath = [IO.Path]::GetFullPath($OutputFile)
    if ($inputPath -eq $outputPath) { throw 'Input and output must differ' }
    if (-not (Test-Path -LiteralPath $inputPath -PathType Leaf)) { throw "Input file not found: $inputPath" }
    $outDir = Split-Path -Parent $outputPath
    New-Item -ItemType Directory -Path $outDir -Force | Out-Null
    $tempPath = "$outputPath.partial-$([guid]::NewGuid().ToString('N'))"

    $rootKey = Resolve-BackupKeyBytes $KeyFile
    $sub = Get-BackupSubKeys $rootKey
    $iv = [Security.Cryptography.RandomNumberGenerator]::GetBytes(16)
    $aes = [Security.Cryptography.Aes]::Create()
    $aes.KeySize = 256
    $aes.Mode = [Security.Cryptography.CipherMode]::CBC
    $aes.Padding = [Security.Cryptography.PaddingMode]::PKCS7
    $aes.Key = $sub.Enc
    $aes.IV = $iv
    try {
        $input = [IO.File]::OpenRead($inputPath)
        $output = [IO.File]::Open($tempPath, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write, [IO.FileShare]::None)
        try {
            $magic = [Text.Encoding]::ASCII.GetBytes($script:Magic)
            $output.Write($magic, 0, $magic.Length)
            $output.Write($iv, 0, $iv.Length)
            $encryptor = $aes.CreateEncryptor()
            $crypto = [Security.Cryptography.CryptoStream]::new($output, $encryptor, [Security.Cryptography.CryptoStreamMode]::Write)
            try { $input.CopyTo($crypto, $script:BufferSize) } finally { $crypto.Dispose() }
        } finally {
            $input.Dispose()
            $output.Dispose()
        }

        $verify = [IO.File]::OpenRead($tempPath)
        try { $mac = Get-StreamHmac -Stream $verify -Length $verify.Length -Key $sub.Mac }
        finally { $verify.Dispose() }
        $append = [IO.File]::Open($tempPath, [IO.FileMode]::Append, [IO.FileAccess]::Write, [IO.FileShare]::None)
        try { $append.Write($mac, 0, $mac.Length) } finally { $append.Dispose() }
        Move-Item -LiteralPath $tempPath -Destination $outputPath -Force
    } finally {
        $aes.Dispose()
        if (Test-Path -LiteralPath $tempPath) { Remove-Item -LiteralPath $tempPath -Force }
    }
    return [pscustomobject]@{
        inputFile = $inputPath
        outputFile = $outputPath
        plaintextBytes = (Get-Item -LiteralPath $inputPath).Length
        encryptedBytes = (Get-Item -LiteralPath $outputPath).Length
        sha256 = (Get-FileHash -LiteralPath $outputPath -Algorithm SHA256).Hash
        keyFingerprint = Get-QqaiBackupKeyFingerprint $KeyFile
    }
}

function Unprotect-QqaiBackupFile {
    param(
        [Parameter(Mandatory)][string]$InputFile,
        [Parameter(Mandatory)][string]$OutputFile,
        [Parameter(Mandatory)][string]$KeyFile,
        [switch]$Force
    )
    $inputPath = [IO.Path]::GetFullPath($InputFile)
    $outputPath = [IO.Path]::GetFullPath($OutputFile)
    if ((Test-Path -LiteralPath $outputPath) -and -not $Force) { throw "Output already exists: $outputPath" }
    $outDir = Split-Path -Parent $outputPath
    New-Item -ItemType Directory -Path $outDir -Force | Out-Null
    $tempPath = "$outputPath.partial-$([guid]::NewGuid().ToString('N'))"
    $test = Test-QqaiBackupFile -InputFile $inputPath -KeyFile $KeyFile
    if (-not $test.hmacValid) { throw 'Encrypted backup HMAC verification failed' }

    $rootKey = Resolve-BackupKeyBytes $KeyFile
    $sub = Get-BackupSubKeys $rootKey
    $in = [IO.File]::OpenRead($inputPath)
    try {
        $header = New-Object byte[] $script:HeaderSize
        $null = $in.Read($header, 0, $header.Length)
        $iv = New-Object byte[] 16
        [Array]::Copy($header, 8, $iv, 0, 16)
        $cipherLength = $in.Length - $script:HeaderSize - $script:HmacSize
        $in.Position = $script:HeaderSize
        $bounded = [QqaiBackup.BoundedReadStream]::new($in, $cipherLength, $true)
        $aes = [Security.Cryptography.Aes]::Create()
        $aes.KeySize = 256
        $aes.Mode = [Security.Cryptography.CipherMode]::CBC
        $aes.Padding = [Security.Cryptography.PaddingMode]::PKCS7
        $aes.Key = $sub.Enc
        $aes.IV = $iv
        try {
            $decryptor = $aes.CreateDecryptor()
            $crypto = [Security.Cryptography.CryptoStream]::new($bounded, $decryptor, [Security.Cryptography.CryptoStreamMode]::Read)
            $output = [IO.File]::Open($tempPath, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write, [IO.FileShare]::None)
            try { $crypto.CopyTo($output, $script:BufferSize) } finally { $crypto.Dispose(); $output.Dispose() }
        } finally { $aes.Dispose() }
        Move-Item -LiteralPath $tempPath -Destination $outputPath -Force
    } finally {
        $in.Dispose()
        if (Test-Path -LiteralPath $tempPath) { Remove-Item -LiteralPath $tempPath -Force }
    }
    return [pscustomobject]@{
        inputFile = $inputPath
        outputFile = $outputPath
        bytes = (Get-Item -LiteralPath $outputPath).Length
        sha256 = (Get-FileHash -LiteralPath $outputPath -Algorithm SHA256).Hash
    }
}

Export-ModuleMember -Function Resolve-BackupKeyBytes, Get-QqaiBackupKeyFingerprint, New-QqaiBackupKey, Test-QqaiBackupFile, Protect-QqaiBackupFile, Unprotect-QqaiBackupFile
