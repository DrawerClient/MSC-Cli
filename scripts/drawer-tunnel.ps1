param(
    [string]$ApiUrl = "http://127.0.0.1:8765",
    [string]$Token = "",
    [string]$Cloudflared = ""
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot

if (-not $Cloudflared) {
    $Cloudflared = Join-Path $root "tools\cloudflared.exe"
}
if (-not (Test-Path $Cloudflared)) {
    New-Item -ItemType Directory -Force (Split-Path $Cloudflared) | Out-Null
    Write-Host "下载 cloudflared ..."
    Invoke-WebRequest "https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-windows-amd64.exe" `
        -OutFile $Cloudflared -UseBasicParsing
}

if ($Token) {
    Write-Host "以命名隧道启动：$ApiUrl"
    & $Cloudflared tunnel --no-autoupdate run --token $Token
} else {
    Write-Host "以临时快速隧道启动：$ApiUrl"
    Write-Host "把输出的 https://*.trycloudflare.com 填到 MSC_DRAWER_API。"
    & $Cloudflared tunnel --no-autoupdate --url $ApiUrl
}
