#Requires -Version 5.1
<#
.SYNOPSIS
  QualityOS CLI (qos-agent / qos) 一键安装脚本（Windows PowerShell）。
.EXAMPLE
  irm https://raw.githubusercontent.com/wychmod/qualityos-agent/main/scripts/install.ps1 | iex
#>
param(
  [string]$Version = "",
  [string]$Channel = "stable",
  [string]$Repo = "wychmod/qualityos-agent",
  [string]$InstallHome = ""
)

$ErrorActionPreference = "Stop"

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

$ApiUrl = if (-not [string]::IsNullOrWhiteSpace($Version)) {
  $tag = if ($Version.StartsWith("v")) { $Version } else { "v$Version" }
  "https://api.github.com/repos/$Repo/releases/tags/$tag"
} elseif ($Channel -eq "nightly") {
  "https://api.github.com/repos/$Repo/releases?per_page=10"
} else {
  "https://api.github.com/repos/$Repo/releases/latest"
}

Write-Host "[QualityOS] 正在获取发行版元数据: $ApiUrl"
$Headers = @{ "User-Agent" = "qualityos-installer"; "Accept" = "application/vnd.github+json" }
$Response = Invoke-RestMethod -Uri $ApiUrl -Headers $Headers
$Release = if ($Response -is [System.Array]) { $Response | Where-Object { -not $_.draft } | Select-Object -First 1 } else { $Response }

if (-not $Release -or -not $Release.tag_name) {
  throw "无法从 GitHub Releases 获取版本元数据（$ApiUrl）。"
}

$Tag = [string]$Release.tag_name
$CleanVersion = $Tag.TrimStart("v", "V")
if ($CleanVersion -notmatch '^[a-zA-Z0-9._-]+$') {
  throw "非法版本号: $CleanVersion"
}

$JarAsset = $Release.assets | Where-Object { $_.name -like "qualityos-boot-*.jar" } | Select-Object -First 1
$SumsAsset = $Release.assets | Where-Object { $_.name -eq "SHA256SUMS" } | Select-Object -First 1
$RuntimeAsset = $Release.assets | Where-Object { $_.name -like "qualityos-runtime-windows-x64-*.zip" } | Select-Object -First 1

if (-not $JarAsset) { throw "Release $Tag 未包含 qualityos-boot-*.jar 资产。" }
if (-not $SumsAsset) { throw "Release $Tag 缺少 SHA256SUMS 校验文件，拒绝安装。" }

$TempDir = Join-Path ([System.IO.Path]::GetTempPath()) ("qualityos-install-" + [Guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force -Path $TempDir | Out-Null

try {
  $SumsFile = Join-Path $TempDir "SHA256SUMS"
  $JarTmp = Join-Path $TempDir $JarAsset.name
  Invoke-WebRequest -Uri $SumsAsset.browser_download_url -OutFile $SumsFile -UseBasicParsing
  Invoke-WebRequest -Uri $JarAsset.browser_download_url -OutFile $JarTmp -UseBasicParsing

  $ExpectedLine = Get-Content $SumsFile | Where-Object { $_ -match "\s+\*?$([Regex]::Escape($JarAsset.name))$" } | Select-Object -First 1
  if (-not $ExpectedLine) { throw "SHA256SUMS 未包含 $($JarAsset.name) 的校验和。" }
  $ExpectedHash = ($ExpectedLine.Trim() -split '\s+')[0].ToLowerInvariant()
  $ActualHash = (Get-FileHash -Path $JarTmp -Algorithm SHA256).Hash.ToLowerInvariant()
  if ($ExpectedHash -ne $ActualHash) {
    throw "SHA-256 校验失败（期望 $ExpectedHash，实际 $ActualHash），已中止安装。"
  }

  $TargetJar = Join-Path $ReleasesDir "qualityos-boot-$CleanVersion.jar"
  Move-Item -Force -Path $JarTmp -Destination $TargetJar

  if ($RuntimeAsset) {
    Write-Host "[QualityOS] 检测到零依赖 Windows JRE 运行时包，正在下载并解压..."
    $RtZip = Join-Path $TempDir $RuntimeAsset.name
    Invoke-WebRequest -Uri $RuntimeAsset.browser_download_url -OutFile $RtZip -UseBasicParsing
    $RtExpected = Get-Content $SumsFile | Where-Object { $_ -match "\s+\*?$([Regex]::Escape($RuntimeAsset.name))$" } | Select-Object -First 1
    if ($RtExpected) {
      $RtExpHash = ($RtExpected.Trim() -split '\s+')[0].ToLowerInvariant()
      $RtActHash = (Get-FileHash -Path $RtZip -Algorithm SHA256).Hash.ToLowerInvariant()
      if ($RtExpHash -ne $RtActHash) { throw "JRE 包 SHA-256 校验失败。" }
    }
    $RuntimeDir = Join-Path $InstallHome "runtime"
    if (Test-Path $RuntimeDir) { Remove-Item -Recurse -Force $RuntimeDir }
    Expand-Archive -Path $RtZip -DestinationPath $RuntimeDir -Force
  }

  $PointerRel = "releases/qualityos-boot-$CleanVersion.jar"
  [System.IO.File]::WriteAllText((Join-Path $LibDir "current.txt"), "$PointerRel`n", [System.Text.UTF8Encoding]::new($false))

  $Manifest = @{
    version     = $CleanVersion
    channel     = $Channel
    repo        = $Repo
    activeJar   = $PointerRel
    previousJar = $null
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
  if (($env:Path -split ';') -notcontains $BinDir) {
    $env:Path = "$BinDir;$env:Path"
  }

  Write-Host "[QualityOS] 安装成功！版本: $CleanVersion"
  & (Join-Path $BinDir "qos-agent.cmd") --version
} finally {
  if (Test-Path $TempDir) { Remove-Item -Recurse -Force $TempDir -ErrorAction SilentlyContinue }
}
