# Lyricon v3 正式版打包脚本（与 tools\build-quick.ps1 同一套清理/归档流程）
# 流程：清空 build\all-apks\release（旧包先搬归档）→ 编译 :app:bundleLibCompileToJarStandardRelease + :lyricon:assembleStandardRelease
#       → 产物搬进 D:\Android\词岛APK归档 → 删掉 build\distributions 里的 zip
# 版本号由根 build.gradle.kts 在构建成功后自动进位，本脚本不手动改
# 用法: powershell -ExecutionPolicy Bypass -File build_release.ps1

$ErrorActionPreference = "Stop"
$root = $PSScriptRoot
Set-Location $root

$env:JAVA_HOME = if (Test-Path 'D:\Android\Android Studio\jbr') { 'D:\Android\Android Studio\jbr' } else { $env:JAVA_HOME }
$env:ANDROID_HOME = 'D:\Android\Sdk'
$env:PATH = "$env:JAVA_HOME\bin;$env:ANDROID_HOME\platform-tools;$env:PATH"

$ArchiveDir = 'D:\Android\词岛APK归档'
$apkDir = Join-Path $root 'build\all-apks\release'
$zipDir = Join-Path $root 'build\distributions'
New-Item -ItemType Directory -Path $ArchiveDir -Force | Out-Null

# 彻底删除（不进回收站）
function Remove-Hard {
    param([string]$Path)
    if (-not (Test-Path -LiteralPath $Path)) { return }
    if (Test-Path -LiteralPath $Path -PathType Container) {
        [System.IO.Directory]::Delete($Path, $true)
    } else {
        [System.IO.File]::Delete($Path)
    }
}

# 把目录里的 APK 搬到归档（同名覆盖，只留最新一份）
function Move-ApksToArchive {
    param([string]$From, [string]$To)
    if (-not (Test-Path -LiteralPath $From)) { return }
    foreach ($f in @(Get-ChildItem -LiteralPath $From -Filter *.apk -ErrorAction SilentlyContinue)) {
        $dst = Join-Path $To $f.Name
        if (Test-Path -LiteralPath $dst) { Remove-Hard $dst }
        Move-Item -LiteralPath $f.FullName -Destination $dst -Force
    }
}

# 删掉 distributions 里的 zip（只是版本号提交的中转，每次构建都会重新生成）
function Clear-ZipArtifacts {
    param([string]$Dir)
    if (Test-Path -LiteralPath $Dir) {
        Get-ChildItem -LiteralPath $Dir -Filter *.zip -ErrorAction SilentlyContinue | ForEach-Object {
            Remove-Hard $_.FullName
        }
    }
}

# 0. 清掉昨天及更早的临时产物（日志、截图）
$cleanTemp = Join-Path $root 'tools\clean-temp.ps1'
if (Test-Path -LiteralPath $cleanTemp) { & $cleanTemp }

# 1. 构建前清空
Move-ApksToArchive -From $apkDir -To $ArchiveDir

# 2. 构建
Write-Host "开始构建正式版（:app:bundleLibCompileToJarStandardRelease + :lyricon:assembleStandardRelease）..." -ForegroundColor Cyan
$sw = [System.Diagnostics.Stopwatch]::StartNew()
& .\gradlew.bat :app:bundleLibCompileToJarStandardRelease :lyricon:assembleStandardRelease
if ($LASTEXITCODE -ne 0) { Write-Error "构建失败"; exit 1 }
$sw.Stop()

# 3. 本次产物（实际文件名是 词岛-<版本>-release.apk）
$made = @(Get-ChildItem -LiteralPath $apkDir -Filter *.apk -ErrorAction SilentlyContinue)
if ($made.Count -eq 0) { Write-Error "找不到 APK"; exit 1 }
$apk = $made | Sort-Object LastWriteTime -Descending | Select-Object -First 1
$versionName = if ($apk.Name -match '词岛-([\d.]+)-release') { $Matches[1] } else { '未知' }

# 4. 搬归档 + 清 zip
Move-ApksToArchive -From $apkDir -To $ArchiveDir
Clear-ZipArtifacts -Dir $zipDir

# 5. 归档目录只保留最近 10 个包，更旧的删掉
$archiveList = @(Get-ChildItem -LiteralPath $ArchiveDir -Filter *.apk -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending)
if ($archiveList.Count -gt 10) {
    $archiveList | Select-Object -Skip 10 | ForEach-Object { Remove-Hard $_.FullName }
    Write-Host ("归档清理：保留最近 10 个，删除 {0} 个" -f ($archiveList.Count - 10)) -ForegroundColor DarkGray
}

$finalPath = Join-Path $ArchiveDir $apk.Name
Write-Host ""
Write-Host ("构建完成，耗时 {0} 秒" -f [math]::Round($sw.Elapsed.TotalSeconds, 0)) -ForegroundColor Green
Write-Host ("版本: {0}  （code 见构建输出 commitVersionRelease 一行）" -f $versionName) -ForegroundColor Green
Write-Host ("产物: {0}" -f $finalPath) -ForegroundColor Green
Write-Host ("大小: {0} MB" -f [math]::Round($apk.Length / 1MB, 2)) -ForegroundColor Green
Write-Host ("all-apks 剩余: {0} 个（已清空）" -f (Get-ChildItem -LiteralPath $apkDir -File -ErrorAction SilentlyContinue).Count) -ForegroundColor DarkGray

$install = Read-Host "是否安装到手机？(是/否)"
if ($install -eq "是") { & adb install -r $finalPath }
