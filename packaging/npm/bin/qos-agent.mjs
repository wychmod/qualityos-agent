#!/usr/bin/env node
import { spawn } from 'node:child_process'
import { resolveActiveJar, resolveInstallHome, resolveJavaBinary } from '../lib/runtime.mjs'

const home = resolveInstallHome()
const jarPath = resolveActiveJar(home)

if (!jarPath) {
  console.error(`[QualityOS] 尚未下载运行包（目录：${home}）。`)
  console.error('[QualityOS] 请运行 npm rebuild @qualityos/cli 或执行安装脚本：')
  console.error('  Windows: irm https://raw.githubusercontent.com/wychmod/qualityos-agent/main/scripts/install.ps1 | iex')
  console.error('  macOS/Linux: curl -fsSL https://raw.githubusercontent.com/wychmod/qualityos-agent/main/scripts/install.sh | sh')
  process.exit(1)
}

const javaBin = resolveJavaBinary(home)
const child = spawn(javaBin, ['-jar', jarPath, ...process.argv.slice(2)], {
  stdio: 'inherit',
  windowsHide: false,
})

child.on('error', (err) => {
  console.error(`[QualityOS] 启动失败（${javaBin}）：${err.message}`)
  console.error('[QualityOS] 请确认已安装 JDK 21+ 或使用包含内置 JRE 的官方安装包。')
  process.exit(1)
})

child.on('exit', (code, signal) => {
  if (signal) {
    process.kill(process.pid, signal)
  } else {
    process.exit(code ?? 0)
  }
})
