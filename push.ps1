# 一键提交并推送到 GitHub
# 用法:
#   .\push.ps1                 使用默认提交说明（含时间）
#   .\push.ps1 "修复登录问题"   使用自定义提交说明

param(
    [string]$Message = ""
)

$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot

# Clash 核心 API（FlClash），用于临时开启本地代理端口
$clashApi = 'http://127.0.0.1:9090'
$tempPort = 7897
$tempProxy = "http://127.0.0.1:$tempPort"
$portOpened = $false

function Test-GitHub {
    param([string]$Proxy)

    $curlArgs = @('-s', '-o', 'NUL', '-w', '%{http_code}', '-m', '10')
    if ($Proxy) { $curlArgs += @('-x', $Proxy) }
    $curlArgs += 'https://github.com'

    $code = & curl.exe @curlArgs 2>$null
    return ("$code".Trim() -eq '200')
}

try {
    # 1. 确认当前目录是 Git 仓库
    $inRepo = & git rev-parse --is-inside-work-tree 2>$null
    if ("$inRepo".Trim() -ne 'true') {
        Write-Host "当前目录不是 Git 仓库" -ForegroundColor Red
        exit 1
    }

    # 2. 确定网络通道：优先直连，不通再临时开启本地代理端口
    $useProxy = $null
    if (Test-GitHub) {
        Write-Host "网络：直连 GitHub 正常" -ForegroundColor Green
    }
    else {
        Write-Host "直连失败，尝试通过 FlClash 开启本地代理端口 $tempPort ..." -ForegroundColor Yellow
        try {
            $body = '{"mixed-port":' + $tempPort + '}'
            Invoke-RestMethod -Method Patch -Uri "$clashApi/configs" -ContentType 'application/json' -Body $body -TimeoutSec 5 | Out-Null
            $portOpened = $true
            Start-Sleep -Milliseconds 800
        }
        catch {
            Write-Host "无法连接 FlClash 控制端口，请先启动 FlClash 并开启系统代理" -ForegroundColor Red
            exit 1
        }

        if (Test-GitHub $tempProxy) {
            $useProxy = $tempProxy
            Write-Host "网络：已通过本地代理 $tempPort 连接 GitHub" -ForegroundColor Green
        }
        else {
            Write-Host "代理已开启但仍无法访问 GitHub，请检查 FlClash 节点是否可用" -ForegroundColor Red
            exit 1
        }
    }

    # 3. 暂存并提交
    $changes = & git status --porcelain
    if ("$changes".Trim().Length -gt 0) {
        if ([string]::IsNullOrWhiteSpace($Message)) {
            $Message = "更新于 " + (Get-Date -Format 'yyyy-MM-dd HH:mm')
        }

        & git add -A
        & git commit -m $Message
        if ($LASTEXITCODE -ne 0) {
            Write-Host "提交失败，请检查上面的报错信息" -ForegroundColor Red
            exit 1
        }
        Write-Host "已提交：$Message" -ForegroundColor Green
    }
    else {
        Write-Host "没有需要提交的改动，直接尝试推送" -ForegroundColor Yellow
    }

    # 4. 推送
    if ($useProxy) {
        & git -c "http.proxy=$useProxy" -c "https.proxy=$useProxy" push -u origin HEAD
    }
    else {
        & git push -u origin HEAD
    }

    if ($LASTEXITCODE -ne 0) {
        Write-Host "推送失败，请查看终端中的错误信息" -ForegroundColor Red
        exit 1
    }

    $url = & git remote get-url origin
    Write-Host "推送完成：$url" -ForegroundColor Green
}
finally {
    # 5. 恢复代理配置，避免本地端口长期对外开放
    if ($portOpened) {
        try {
            Invoke-RestMethod -Method Patch -Uri "$clashApi/configs" -ContentType 'application/json' -Body '{"mixed-port":0}' -TimeoutSec 5 | Out-Null
        }
        catch { }
    }
}
