param(
    [string]$Version = "0.1.0",
    [string]$Output = "dist",
    [switch]$WithServer
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

$javaHome = $env:JAVA_HOME
if (-not $javaHome -or -not (Test-Path (Join-Path $javaHome "bin\jpackage.exe"))) {
    $candidates = @(
        "C:\Users\$env:USERNAME\.jdks\ms-21.0.10",
        "C:\Program Files\Java\jdk-21",
        "C:\Program Files\Eclipse Adoptium\jdk-21*"
    )
    foreach ($candidate in $candidates) {
        $resolved = Get-Item $candidate -ErrorAction SilentlyContinue
        if ($resolved -and (Test-Path (Join-Path $resolved.FullName "bin\jpackage.exe"))) {
            $javaHome = $resolved.FullName
            break
        }
    }
}
if (-not $javaHome) {
    throw "找不到 JDK 21 的 jpackage.exe，请先设置 JAVA_HOME"
}

Write-Host "使用 JDK: $javaHome"
& .\gradlew.bat --offline --no-daemon installDist
if ($LASTEXITCODE -ne 0) { throw "Gradle installDist 失败" }

$lib = Join-Path $root "build-out\install\MSC\lib"
$mainJar = Get-ChildItem $lib -Filter "MSC-*.jar" | Select-Object -First 1
if (-not $mainJar) { throw "找不到主 jar" }

$dest = Join-Path $root $Output
New-Item -ItemType Directory -Force $dest | Out-Null
$appDir = Join-Path $dest "DrawerClient"
if (Test-Path $appDir) { Remove-Item $appDir -Recurse -Force }

$jpackage = Join-Path $javaHome "bin\jpackage.exe"
Write-Host "打包 DrawerClient.exe ..."
& $jpackage `
    --type app-image `
    --name DrawerClient `
    --dest $dest `
    --input $lib `
    --main-jar $mainJar.Name `
    --main-class dev.msc.client.MscClient `
    --app-version $Version `
    --icon (Join-Path $root "src\main\resources\msc\drawer.ico") `
    --vendor "Drawer MSC" `
    --description "Drawer Client - Minecraft client and Paper host" `
    --java-options "-Dfile.encoding=UTF-8" `
    --java-options "-Dstdout.encoding=UTF-8" `
    --java-options "-Dstderr.encoding=UTF-8" `
    --java-options "-Dmsc.server.dir=`$APPDIR\server" `
    --java-options "-javaagent:`$APPDIR\$($mainJar.Name)"
if ($LASTEXITCODE -ne 0) { throw "jpackage 失败" }

$serverTarget = Join-Path $appDir "app\server"
if ($WithServer) {
    if (Test-Path $serverTarget) { Remove-Item $serverTarget -Recurse -Force }
    Write-Host "复制本地 server 目录（可能较大）..."
    Copy-Item (Join-Path $root "server") $serverTarget -Recurse -Force
} else {
    New-Item -ItemType Directory -Force $serverTarget | Out-Null
    Write-Host "未复制 server/；可把现有服务端目录放到 $serverTarget"
}

Write-Host ""
Write-Host "完成：$appDir\DrawerClient.exe"
Write-Host "服务端目录：$serverTarget"
