# 方向锁监控：每 0.8 秒读一次 accelerometer_rotation，变了就记下当时的前台应用
# 用法：pwsh -File tools\watch-rotation.ps1   （Ctrl+C 结束；日志 D:\Android\chidao\build\rotate-watch.log）
$adb = "D:\Android\Sdk\platform-tools\adb.exe"
$log = "D:\Android\chidao\build\rotate-watch.log"
$last = $null
while ($true) {
    try {
        $v = (& $adb -s 160cea19 shell settings get system accelerometer_rotation).Trim()
        if ($v -ne $last) {
            $top = (& $adb -s 160cea19 shell "dumpsys activity activities | grep -m1 topResumedActivity" 2>$null)
            $ur = (& $adb -s 160cea19 shell settings get system user_rotation).Trim()
            $line = "{0}  accelerometer_rotation={1}  user_rotation={2}  top={3}" -f (Get-Date -Format "HH:mm:ss"), $v, $ur, ($top -join " ")
            Add-Content -Path $log -Value $line -Encoding UTF8
            $last = $v
        }
    } catch {
        Add-Content -Path $log -Value ("{0}  adb 读失败：{1}" -f (Get-Date -Format "HH:mm:ss"), $_.Exception.Message) -Encoding UTF8
    }
    Start-Sleep -Milliseconds 800
}
