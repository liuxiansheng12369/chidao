# 清理临时产物：只保留今天的日期目录，昨天及更早的全部删除
# 目录结构：D:\Android\词岛临时产物\<yyyy-MM-dd>\ （日志、截图都往当天目录里放）
# 用法：.\tools\clean-temp.ps1      被三个编包脚本自动调用

param(
    [string]$Base = 'D:\Android\词岛临时产物'
)

$today = Get-Date -Format 'yyyy-MM-dd'
if (-not (Test-Path -LiteralPath $Base)) { return }

$oldDirs = @(Get-ChildItem -LiteralPath $Base -Directory -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -match '^\d{4}-\d{2}-\d{2}$' -and $_.Name -ne $today })

if ($oldDirs.Count -eq 0) { return }

foreach ($d in $oldDirs) {
    try { [System.IO.Directory]::Delete($d.FullName, $true) }
    catch { Write-Host ("临时产物清理失败 {0}: {1}" -f $d.Name, $_.Exception.Message) -ForegroundColor DarkYellow }
}

Write-Host ("临时产物清理：删除 {0} 个旧日期目录，保留 {1}" -f $oldDirs.Count, $today) -ForegroundColor DarkGray
