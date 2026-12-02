# 词岛测试版快速编译（唯一标准编包入口）
# 用法：.\tools\build-quick.ps1
# 产物：D:\Android\词岛APK归档\词岛-<版本>-debug.apk（build 里不留包）
# 流程：编译前清空 build\all-apks\debug → 编译 :lyricon:assembleStandardDebug
#       → 把包搬到归档目录 → 删掉 build\distributions 里的 zip
# 为什么：all-apks 曾累积 290 个 APK 共 6GB，zipDebugApks 每次重压要 3 分钟；清空后完整编译 38 秒
# 注意：不要用 -x zipDebugApks 跳过 zip —— commitVersionTest 挂在 zip 后面，跳过会导致版本号不提交

param(
    [string]$ArchiveDir = 'D:\Android\词岛APK归档'
)

$ErrorActionPreference = 'Stop'
$root = 'D:\Android\chidao'
Set-Location $root
$env:JAVA_HOME = 'D:\Android\Android Studio\jbr'
$env:ANDROID_HOME = 'D:\Android\Sdk'

$apkDir = Join-Path $root 'build\all-apks\debug'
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

# 把目录里已有的包搬到归档（同名覆盖，只留最新一份）
function Move-ApksToArchive {
    param([string]$From, [string]$To)
    if (-not (Test-Path -LiteralPath $From)) { return }
    $list = @(Get-ChildItem -LiteralPath $From -Filter *.apk -ErrorAction SilentlyContinue)
    foreach ($f in $list) {
        $dst = Join-Path $To $f.Name
        if (Test-Path -LiteralPath $dst) { Remove-Hard $dst }
        Move-Item -LiteralPath $f.FullName -Destination $dst -Force
    }
}

# 0. 清掉昨天及更早的临时产物（日志、截图）
$cleanTemp = Join-Path $root 'tools\clean-temp.ps1'
if (Test-Path -LiteralPath $cleanTemp) { & $cleanTemp }

# 1. 编译前清空
Move-ApksToArchive -From $apkDir -To $ArchiveDir

# 2. 编译
Write-Host '开始编译（:lyricon:assembleStandardDebug）...' -ForegroundColor Cyan
$sw = [System.Diagnostics.Stopwatch]::StartNew()
& .\gradlew.bat :lyricon:assembleStandardDebug --console=plain
if ($LASTEXITCODE -ne 0) { Write-Error '编译失败'; exit 1 }
$sw.Stop()

# 3. 编译后移包 + 清空
$made = @(Get-ChildItem -LiteralPath $apkDir -Filter *.apk -ErrorAction SilentlyContinue)
Move-ApksToArchive -From $apkDir -To $ArchiveDir

# 4. 清掉 distributions 里的 zip：它只是版本号提交（commitVersionTest）的中转产物，
#    内容就是一个 APK 的重压缩，留着重占 20MB+，下次编译还会重新生成
$zipDir = Join-Path $root 'build\distributions'
if (Test-Path -LiteralPath $zipDir) {
    Get-ChildItem -LiteralPath $zipDir -Filter *.zip -ErrorAction SilentlyContinue | ForEach-Object {
        Remove-Hard $_.FullName
    }
}

# 5. 归档目录只保留最近 10 个包，更旧的删掉
$archiveList = @(Get-ChildItem -LiteralPath $ArchiveDir -Filter *.apk -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending)
if ($archiveList.Count -gt 10) {
    $archiveList | Select-Object -Skip 10 | ForEach-Object { Remove-Hard $_.FullName }
    Write-Host ("归档清理：保留最近 10 个，删除 {0} 个" -f ($archiveList.Count - 10)) -ForegroundColor DarkGray
}

Write-Host ''
Write-Host ("编译完成，耗时 {0} 秒" -f [math]::Round($sw.Elapsed.TotalSeconds, 0)) -ForegroundColor Green
foreach ($f in $made) {
    $final = Join-Path $ArchiveDir $f.Name
    Write-Host ("产物: {0}  {1}MB" -f $f.Name, [math]::Round($f.Length / 1MB, 2)) -ForegroundColor Green
    Write-Host ("位置: {0}" -f $final) -ForegroundColor Green
}
Write-Host ("all-apks 剩余: {0} 个（已清空）" -f (Get-ChildItem -LiteralPath $apkDir -File -ErrorAction SilentlyContinue).Count) -ForegroundColor DarkGray
