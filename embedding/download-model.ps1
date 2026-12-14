# Download BAAI/bge-small-zh-v1.5 into embedding/models (not tracked by git).
# Usage: powershell -ExecutionPolicy Bypass -File embedding/download-model.ps1
#   -Backend modelscope (default, faster in CN) | hf (huggingface mirror)
param(
    [ValidateSet("modelscope", "hf")]
    [string]$Backend = "modelscope",
    [string]$Target = (Join-Path $PSScriptRoot "models\bge-small-zh-v1.5")
)

$ErrorActionPreference = "Stop"
if (-not (Test-Path $Target)) { New-Item -ItemType Directory -Force -Path $Target | Out-Null }

if ($Backend -eq "modelscope") {
    python -m pip install -U modelscope
    modelscope download --model BAAI/bge-small-zh-v1.5 --local_dir $Target
} else {
    $env:HF_ENDPOINT = "https://hf-mirror.com"
    python -m pip install -U huggingface_hub
    huggingface-cli download BAAI/bge-small-zh-v1.5 --local-dir $Target
}

$need = @("config.json", "tokenizer.json", "tokenizer_config.json")
$missing = $need | Where-Object { -not (Test-Path (Join-Path $Target $_)) }
if ($missing.Count -gt 0) {
    Write-Error ("Download incomplete, missing: " + ($missing -join ", "))
} else {
    $size = (Get-ChildItem $Target -Recurse -File | Measure-Object Length -Sum).Sum / 1MB
    Write-Host ("OK: {0} ({1:N0} MB)" -f $Target, $size)
}
