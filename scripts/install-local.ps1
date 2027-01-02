#Requires -Version 5.1
<#
.SYNOPSIS
  从本地源码仓将 qualityos-boot 构建产物安装/热更新为全局 qos-agent / qos 命令（Windows）。
.EXAMPLE
  .\scripts\install-local.ps1
  .\scripts\install-local.ps1 -Rebuild
#>
param(
  [switch]$Rebuild,
  [string]$InstallHome = ""
)

$ErrorActionPreference = "Stop"
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path

if ($Rebuild) {
  Write-Host "[QualityOS] 正在重新构建可执行胖包..."
  Push-Location $RepoRoot
  try {
    & mvn -B -pl qualityos-boot clean package -am -DskipTests '-Dspotless.check.skip=true' '-Dcheckstyle.skip=true' '-Dpmd.skip=true' '-Dspotbugs.skip=true'
    if ($LASTEXITCODE -ne 0) { throw "Maven 构建失败（退出码 $LASTEXITCODE）。" }
  } finally {
    Pop-Location
  }
}

$BootTarget = Join-Path $RepoRoot "qualityos-boot\target"
$Jar = Get-ChildItem -Path $BootTarget -Filter "qualityos-boot-*.jar" |
  Where-Object { $_.Name -notlike "*-sources.jar" -and $_.Name -notlike "*-javadoc.jar" -and $_.Name -notlike "*.original" } |
  Sort-Object LastWriteTime -Descending |
  Select-Object -First 1

if (-not $Jar) {
  throw "未找到 $BootTarget\qualityos-boot-*.jar，请先运行 mvn -B package -DskipTests 或加 -Rebuild 参数。"
}

if ([string]::IsNullOrWhiteSpace($InstallHome)) {
  if ($env:QUALITYOS_HOME) {
    $InstallHome = $env:QUALITYOS_HOME
  } else {
    $InstallHome = Join-Path $env:USERPROFILE ".qualityos-cli"
  }
}

$BinDir = Join-Path $InstallHome "bin"
$LibDir = Join-Path $InstallHome "lib"
$ReleasesDir = Join-Path $LibDir "releases"
New-Item -ItemType Directory -Force -Path $BinDir, $ReleasesDir | Out-Null

$Version = $Jar.BaseName -replace '^qualityos-boot-', ''
$TargetJar = Join-Path $ReleasesDir $Jar.Name
$PreviousPointer = $null
$PointerFile = Join-Path $LibDir "current.txt"
if (Test-Path $PointerFile) {
  $PreviousPointer = (Get-Content $PointerFile -Raw).Trim()
}

# 若同版本包被旧终端锁住，改写带时间戳的不可变文件名确保 Windows 无锁更新
try {
  Copy-Item -Force -Path $Jar.FullName -Destination $TargetJar
} catch {
  $Stamp = Get-Date -Format "yyyyMMddHHmmss"
  $TargetJar = Join-Path $ReleasesDir "qualityos-boot-$Version-local.$Stamp.jar"
  Copy-Item -Force -Path $Jar.FullName -Destination $TargetJar
}

$ActualHash = (Get-FileHash -Path $TargetJar -Algorithm SHA256).Hash.ToLowerInvariant()
$PointerRel = "releases/" + (Split-Path $TargetJar -Leaf)
[System.IO.File]::WriteAllText($PointerFile, "$PointerRel`n", [System.Text.UTF8Encoding]::new($false))

$Manifest = @{
  version     = $Version
  channel     = "stable"
  repo        = "wychmod/qualityos-agent"
  activeJar   = $PointerRel
  previousJar = if ($PreviousPointer -and $PreviousPointer -ne $PointerRel) { $PreviousPointer } else { $null }
  sha256      = $ActualHash
  installedAt = (Get-Date).ToUniversalTime().ToString("o")
} | ConvertTo-Json -Depth 4
[System.IO.File]::WriteAllText((Join-Path $InstallHome "install-manifest.json"), "$Manifest`n", [System.Text.UTF8Encoding]::new($false))

$CmdBody = @'
@echo off
setlocal enabledelayedexpansion
set "QOS_HOME=%~dp0.."
set "JAVA_BIN=%QOS_HOME%\runtime\bin\java.exe"
if not exist "%JAVA_BIN%" (
  if defined JAVA_HOME (
    set "JAVA_BIN=%JAVA_HOME%\bin\java.exe"
  ) else (
    set "JAVA_BIN=java"
  )
)
set "JAR_REL=qualityos-boot.jar"
if exist "%QOS_HOME%\lib\current.txt" (
  set /p JAR_REL=<"%QOS_HOME%\lib\current.txt"
)
set "JAR_PATH=%QOS_HOME%\lib\%JAR_REL:/=\%"
if not exist "%JAR_PATH%" (
  echo [QualityOS] Executable JAR not found: %JAR_PATH% 1>&2
  exit /b 1
)
"%JAVA_BIN%" -jar "%JAR_PATH%" %*
exit /b %ERRORLEVEL%
'@
$CmdBodyCrlf = ($CmdBody -replace "\r?\n", "`r`n") + "`r`n"
[System.IO.File]::WriteAllText((Join-Path $BinDir "qos-agent.cmd"), $CmdBodyCrlf, [System.Text.ASCIIEncoding]::new())
[System.IO.File]::WriteAllText((Join-Path $BinDir "qos.cmd"), $CmdBodyCrlf, [System.Text.ASCIIEncoding]::new())

$UserPath = [Environment]::GetEnvironmentVariable("Path", "User")
$Parts = if ($UserPath) { $UserPath -split ';' | Where-Object { $_ -ne "" } } else { @() }
if ($Parts -notcontains $BinDir) {
  $NewPath = ($Parts + $BinDir) -join ';'
  [Environment]::SetEnvironmentVariable("Path", $NewPath, "User")
  Write-Host "[QualityOS] 已将 $BinDir 加入当前用户 PATH（新开终端生效）。"
}

Write-Host "[QualityOS] 本地安装完成：$TargetJar"
Write-Host "[QualityOS] SHA-256：$ActualHash"
Write-Host "[QualityOS] 命令入口：$BinDir\qos-agent.cmd （短别名：qos）"
