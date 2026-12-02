# 词岛正式版一键发布：建 Release + 挂正式 APK + 核对附件
# 用法：
#   预览（不上传，默认）：
#   pwsh -NoProfile -File .\tools\publish-release.ps1 -VersionName 2.7.0 -VersionCode 2927 `
#        -Apk .\build\all-apks\release\词岛-2.7.0-release-arm64-v8a.apk -Notes .\docs\release-notes-2.7.0.md
# 令牌来源（按顺序找，命中即用）：
#   1) 环境变量 CHIDAO_GH_TOKEN
#   2) %USERPROFILE%\.config\chidao\github_token.txt（文件只有一行）
# 令牌不入库、不打印、不外传。
# 安全闸门：不传 -Confirmed 时脚本只打印将要发布的内容并退出，绝不改线上；用户确认后才带 -Confirmed 执行。
# 说明：本机 GitHub 必须走代理，脚本自动挑 7897（系统代理）或 7899（备用内核），全流程显式 -Proxy。

param(
    [Parameter(Mandatory = $true)][string]$VersionName,
    [Parameter(Mandatory = $true)][int]$VersionCode,
    [Parameter(Mandatory = $true)][string]$Apk,
    [Parameter(Mandatory = $true)][string]$Notes,
    [string]$Owner = 'Xposed-Modules-Repo',
    [string]$Repo = 'io.github.liuxiansheng12369.chidao',
    [string]$Target = 'main',
    [switch]$ReadOnly,
    [switch]$Confirmed   # 用户已明确同意正文与排版、允许上传；不带此开关只预览不上传
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

function Get-Token {
    if ($env:CHIDAO_GH_TOKEN) { return $env:CHIDAO_GH_TOKEN.Trim() }
    $f = Join-Path $env:USERPROFILE '.config\chidao\github_token.txt'
    if (Test-Path -LiteralPath $f) {
        $t = (Get-Content -LiteralPath $f -Raw).Trim()
        if ($t) { return $t }
    }
    throw "没找到 GitHub 令牌：请设置环境变量 CHIDAO_GH_TOKEN，或把令牌写入 $f"
}

function Resolve-Proxy {
    $ports = @(7897, 7899)
    foreach ($p in $ports) {
        $conn = Get-NetTCPConnection -State Listen -LocalPort $p -ErrorAction SilentlyContinue
        if ($conn) {
            $uri = "http://127.0.0.1:$p"
            try {
                # 未认证探测会被 api 限流返回 403，403 也说明代理链路是通的，只排除连不上/5xx
                $r = Invoke-WebRequest -Uri 'https://api.github.com' -Proxy $uri -TimeoutSec 8 -UseBasicParsing -SkipHttpErrorCheck -ErrorAction Stop
                if ($r.StatusCode -lt 500) {
                    Write-Host "代理：$uri（探测状态 $($r.StatusCode)）"
                    return $uri
                }
            } catch { }
        }
    }
    $script = 'G:\上游源码\启动代理\proxy.ps1'
    if (-not (Test-Path -LiteralPath $script)) { throw "代理都不通，且没有备用脚本 $script" }
    Write-Host '7897 / 7899 都不通，拉起备用内核 7899…'
    & pwsh -NoProfile -ExecutionPolicy Bypass -File $script -Port 7899 | Write-Host
    $uri = 'http://127.0.0.1:7899'
    Invoke-WebRequest -Uri 'https://api.github.com' -Proxy $uri -TimeoutSec 15 -UseBasicParsing -SkipHttpErrorCheck -ErrorAction Stop | Out-Null
    return $uri
}

$proxyUri = Resolve-Proxy
$token = Get-Token
$headers = @{
    Authorization          = "Bearer $token"
    Accept                 = 'application/vnd.github+json'
    'X-GitHub-Api-Version' = '2022-11-28'
    'User-Agent'           = 'chidao-release-script'
}
$api = "https://api.github.com/repos/$Owner/$Repo"

function Invoke-GH {
    param([string]$Method, [string]$Url, $Body = $null, [int]$Timeout = 60, [string]$ContentType = 'application/json; charset=utf-8')
    $p = @{ Method = $Method; Uri = $Url; Headers = $headers; Proxy = $proxyUri; TimeoutSec = $Timeout }
    if ($Body -ne $null) { $p['Body'] = $Body; $p['ContentType'] = $ContentType }
    # 经代理偶发 transport EOF，重试三次；DELETE 不重试（幂等性不保证）
    $tries = if ($Method -eq 'DELETE') { 1 } else { 3 }
    for ($i = 1; $i -le $tries; $i++) {
        try { return Invoke-RestMethod @p }
        catch {
            if ($i -eq $tries) { throw }
            Start-Sleep -Seconds (2 * $i)
        }
    }
}

$tag = "$VersionCode-$VersionName"
$assetName = "Chidao-$tag.apk"

$existing = $null
try { $existing = Invoke-GH -Method GET -Url "$api/releases/tags/$tag" -Timeout 20 } catch { $existing = $null }

if ($ReadOnly) {
    if ($existing) {
        Write-Output "已存在：$($existing.tag_name) / $($existing.name) / 附件 $($existing.assets.Count) 个"
        $existing.assets | ForEach-Object { Write-Output ("  {0} / {1:N0} 字节" -f $_.name, $_.size) }
        Write-Output ("页面：" + $existing.html_url)
    } else {
        Write-Output "tag $tag 还没有 Release"
    }
    return
}

if (-not (Test-Path -LiteralPath $Apk)) { throw "APK 不存在：$Apk" }
if (-not (Test-Path -LiteralPath $Notes)) { throw "发版说明不存在：$Notes" }
$body = Get-Content -LiteralPath $Notes -Raw -Encoding UTF8

if (-not $Confirmed) {
    Write-Output '===== 预览模式（未上传，什么都没改）====='
    Write-Output ("tag      : " + $tag)
    Write-Output ("标题     : 词岛 " + $VersionName)
    Write-Output ("附件     : " + $assetName + "（" + (Get-Item -LiteralPath $Apk).Length + " 字节）")
    Write-Output ("将覆盖   : " + $(if ($existing) { "已有同 tag Release（id=$($existing.id)），会先删后建，tag 保留" } else { "无同 tag Release，将新建" }))
    Write-Output ("正文文件 : " + $Notes + "（" + $body.Length + " 字符）")
    Write-Output '----- 正文开始 -----'
    Write-Output $body
    Write-Output '----- 正文结束 -----'
    Write-Output '要让这次内容真正发到线上，需用户确认后加 -Confirmed 再跑一次。'
    return
}

$keptAssets = @()
if ($existing) {
    $keptAssets = @($existing.assets | ForEach-Object { $_.name })
    Write-Output "已存在 tag $tag，先删除旧 Release（id=$($existing.id)），tag 本身保留"
    Invoke-GH -Method DELETE -Url "$api/releases/$($existing.id)" -Timeout 20 | Out-Null
}

$payload = @{
    tag_name         = $tag
    target_commitish = $Target
    name             = "词岛 $VersionName"
    body             = $body
    draft            = $false
    prerelease       = $false
    make_latest      = 'true'
} | ConvertTo-Json -Depth 5

Write-Output "创建 Release：$tag"
$rel = Invoke-GH -Method POST -Url "$api/releases" -Body $payload -Timeout 60

$uploadUrl = ($rel.upload_url -replace '\{.*\}$', '') + "?name=$([uri]::EscapeDataString($assetName))&label=$([uri]::EscapeDataString($assetName))"
$file = Get-Item -LiteralPath $Apk
Write-Output ("上传附件：{0}（{1:N0} 字节）" -f $assetName, $file.Length)
# 上传走 uploads.github.com：本机 Invoke-RestMethod 经代理会 EOF（0 bytes / transport stream），实测 curl 稳定
$curlArgs = @(
    '-sS', '--max-time', '600', '-x', $proxyUri,
    '-H', "Authorization: Bearer $token",
    '-H', 'Accept: application/vnd.github+json',
    '-H', 'Content-Type: application/vnd.android.package-archive',
    '-H', 'User-Agent: chidao-release-script',
    '--data-binary', "@$($file.FullName)",
    '-X', 'POST', $uploadUrl, '-o', 'NUL', '-w', 'HTTP=%{http_code}'
)
$codeLine = ''
for ($i = 1; $i -le 4; $i++) {
    $codeLine = & curl.exe @curlArgs 2>&1
    Write-Output ("上传尝试 $i -> " + $codeLine)
    if ("$codeLine" -match 'HTTP=2') { break }
    if ($i -lt 4) { Start-Sleep -Seconds (3 * $i) }
}
if ("$codeLine" -notmatch 'HTTP=2') { throw "附件上传失败：$codeLine（Release 已建好但没挂上包，重新跑同一命令即可只补传）" }

$check = Invoke-GH -Method GET -Url "$api/releases/tags/$tag" -Timeout 30
$assets = Invoke-GH -Method GET -Url "$api/releases/$($check.id)/assets" -Timeout 30
Write-Output '--- 发布结果 ---'
Write-Output ("tag   : " + $check.tag_name)
Write-Output ("标题  : " + $check.name)
Write-Output ("页面  : " + $check.html_url)
Write-Output ("附件  : ")
$assets | ForEach-Object { Write-Output ("  {0} / {1:N0} 字节 / {2}" -f $_.name, $_.size, $_.browser_download_url) }
Write-Output ("正文长度: " + $check.body.Length + " 字符")
if ($keptAssets.Count -gt 0) { Write-Output ("重建前附件：" + ($keptAssets -join ', ')) }




