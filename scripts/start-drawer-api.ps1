param(
    [string]$Java = "",
    [int]$Port = 8765
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$lib = Join-Path $root "build-out\install\MSC\lib"
if (-not (Test-Path $lib)) {
    throw "请先运行 gradlew installDist"
}
if (-not $Java) {
    $Java = Join-Path $env:JAVA_HOME "bin\java.exe"
}
if (-not (Test-Path $Java)) {
    throw "找不到 java.exe，请设置 JAVA_HOME"
}

$env:DRAWER_PORT = "$Port"
Write-Host "Drawer API 启动于 http://127.0.0.1:$Port"
& $Java -cp "$lib\*" dev.msc.drawer.DrawerServerMain
