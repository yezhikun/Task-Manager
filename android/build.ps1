﻿﻿﻿﻿﻿﻿﻿﻿﻿﻿﻿﻿﻿# 任务管理系统 Android APK 构建脚本
# 依赖：JDK 17（JAVA_HOME）、Android SDK（ANDROID_HOME，含 platforms/android-35、build-tools/36.0.0）
# 说明：aapt2 无法处理中文路径，因此先复制到系统临时目录（纯英文路径）再构建
# 用法：powershell -ExecutionPolicy Bypass -File android\build.ps1

$ErrorActionPreference = 'Stop'
$ProjectRoot = Split-Path -Parent $PSScriptRoot
$Sdk = $env:ANDROID_HOME
if (-not $Sdk) { $Sdk = $env:ANDROID_SDK_ROOT }
if (-not $Sdk) { throw '未找到 ANDROID_HOME / ANDROID_SDK_ROOT' }

$BuildTools = Join-Path $Sdk 'build-tools\36.0.0'
$AndroidJar = Join-Path $Sdk 'platforms\android-35\android.jar'
$JavaHome = $env:JAVA_HOME
if (-not $JavaHome) { throw '未找到 JAVA_HOME' }

$Pkg = Get-Content (Join-Path $ProjectRoot 'package.json') -Raw | ConvertFrom-Json
$Version = $Pkg.version
$Parts = $Version.Split('.')
$VersionCode = [int]$Parts[0] * 10000 + [int]$Parts[1] * 100 + [int]$Parts[2]
$ApkName = "TaskManager-v$Version.apk"

# 复制到纯英文临时目录，规避 aapt2 中文路径问题
$Stage = Join-Path $env:TEMP 'tm_android_stage'
Remove-Item $Stage -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Path $Stage | Out-Null
Copy-Item "$PSScriptRoot\res" -Destination $Stage -Recurse
Copy-Item "$PSScriptRoot\java" -Destination $Stage -Recurse
Copy-Item "$PSScriptRoot\AndroidManifest.xml" $Stage
if (Test-Path "$PSScriptRoot\release.keystore") {
    Copy-Item "$PSScriptRoot\release.keystore" "$Stage\release.keystore"
}

$Out = Join-Path $Stage 'build'
New-Item -ItemType Directory -Path $Out, "$Out\gen", "$Out\classes", "$Out\dex" | Out-Null

Write-Host "==> 1/6 编译资源 (aapt2)"
& "$BuildTools\aapt2.exe" compile --dir "$Stage\res" -o "$Out\res.zip"
if ($LASTEXITCODE -ne 0) { throw 'aapt2 compile 失败' }

Write-Host "==> 2/6 链接资源与清单"
& "$BuildTools\aapt2.exe" link -o "$Out\app-unsigned.apk" -I $AndroidJar `
    --manifest "$Stage\AndroidManifest.xml" "$Out\res.zip" `
    --java "$Out\gen" --min-sdk-version 24 --target-sdk-version 34 `
    --version-code $VersionCode --version-name $Version
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link 失败' }

Write-Host "==> 3/6 编译 Java 源码"
$Sources = @(Get-ChildItem -Path "$Stage\java" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$Sources += @(Get-ChildItem -Path "$Out\gen" -Recurse -Filter R.java | ForEach-Object { $_.FullName })
& "$JavaHome\bin\javac.exe" -encoding UTF-8 -source 8 -target 8 -nowarn `
    -classpath $AndroidJar -d "$Out\classes" $Sources
if ($LASTEXITCODE -ne 0) { throw 'javac 编译失败' }

Write-Host "==> 4/6 转换为 dex"
$Classes = Get-ChildItem -Path "$Out\classes" -Recurse -Filter *.class | ForEach-Object { $_.FullName }
& "$BuildTools\d8.bat" --release --lib $AndroidJar --min-api 24 --output "$Out\dex" $Classes
if ($LASTEXITCODE -ne 0) { throw 'd8 转换失败' }

Write-Host "==> 5/6 打包 classes.dex + 对齐"
Add-Type -AssemblyName System.IO.Compression.FileSystem
$Zip = [System.IO.Compression.ZipFile]::Open("$Out\app-unsigned.apk", 'Update')
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
    $Zip, "$Out\dex\classes.dex", 'classes.dex', 'Optimal') | Out-Null
$Zip.Dispose()
& "$BuildTools\zipalign.exe" -f 4 "$Out\app-unsigned.apk" "$Out\app-aligned.apk"
if ($LASTEXITCODE -ne 0) { throw 'zipalign 失败' }

Write-Host "==> 6/6 签名"
$Keystore = "$Stage\release.keystore"

# 签名密码不写进仓库：优先读环境变量 KEYSTORE_PASS，其次读 android\keystore.properties（已 gitignore）
$StorePass = $env:KEYSTORE_PASS
$PropsFile = Join-Path $PSScriptRoot 'keystore.properties'
if (-not $StorePass -and (Test-Path $PropsFile)) {
    $Line = Get-Content $PropsFile | Where-Object { $_ -match '^\s*storePassword\s*=' } | Select-Object -First 1
    if ($Line) { $StorePass = ($Line -split '=', 2)[1].Trim() }
}
if (-not $StorePass) {
    throw '缺少签名密码：请设置环境变量 KEYSTORE_PASS，或在 android\keystore.properties 中配置 storePassword'
}

if (-not (Test-Path $Keystore)) {
    Write-Host '   生成新的签名证书 release.keystore'
    & "$JavaHome\bin\keytool.exe" -genkeypair -v -keystore $Keystore -alias taskmanager `
        -keyalg RSA -keysize 2048 -validity 10000 `
        -storepass $StorePass -keypass $StorePass `
        -dname "CN=Task Manager, OU=App, O=Task Manager, L=Shanghai, ST=Shanghai, C=CN"
    if ($LASTEXITCODE -ne 0) { throw 'keytool 生成证书失败' }
    Copy-Item $Keystore "$PSScriptRoot\release.keystore"
}
& "$BuildTools\apksigner.bat" sign --ks $Keystore --ks-key-alias taskmanager `
    --ks-pass "pass:$StorePass" --key-pass "pass:$StorePass" `
    --out (Join-Path $ProjectRoot $ApkName) "$Out\app-aligned.apk"
if ($LASTEXITCODE -ne 0) { throw 'apksigner 签名失败' }

& "$BuildTools\apksigner.bat" verify (Join-Path $ProjectRoot $ApkName)
if ($LASTEXITCODE -ne 0) { throw '签名校验失败' }

Write-Host ''
Write-Host "构建完成：$(Join-Path $ProjectRoot $ApkName)"
