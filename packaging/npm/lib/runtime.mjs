import { createHash } from 'node:crypto'
import { existsSync, readFileSync } from 'node:fs'
import { homedir } from 'node:os'
import { join, resolve } from 'node:path'

export function resolveInstallHome(env = process.env) {
  if (env.QUALITYOS_HOME && env.QUALITYOS_HOME.trim()) {
    return resolve(env.QUALITYOS_HOME.trim())
  }
  return join(homedir(), '.qualityos-cli')
}

export function resolveJavaBinary(installHome, env = process.env, platform = process.platform) {
  const exe = platform === 'win32' ? 'java.exe' : 'java'
  const bundled = join(installHome, 'runtime', 'bin', exe)
  if (existsSync(bundled)) {
    return bundled
  }
  if (env.JAVA_HOME && env.JAVA_HOME.trim()) {
    const fromJavaHome = join(env.JAVA_HOME.trim(), 'bin', exe)
    if (existsSync(fromJavaHome)) {
      return fromJavaHome
    }
  }
  return 'java'
}

export function resolveActiveJar(installHome) {
  const libDir = join(installHome, 'lib')
  const pointer = join(libDir, 'current.txt')
  if (existsSync(pointer)) {
    const rel = readFileSync(pointer, 'utf8').trim()
    if (rel && !rel.includes('..')) {
      const candidate = resolve(libDir, rel)
      if (candidate.startsWith(resolve(libDir)) && existsSync(candidate)) {
        return candidate
      }
    }
  }
  const fallback = join(libDir, 'qualityos-boot.jar')
  return existsSync(fallback) ? fallback : null
}

export function parseSha256Sum(sumsText, filename) {
  for (const rawLine of String(sumsText || '').split(/\r?\n/)) {
    const line = rawLine.trim()
    if (!line || line.startsWith('#')) continue
    const parts = line.split(/\s+/)
    if (parts.length < 2) continue
    const hash = parts[0].toLowerCase()
    const file = parts[parts.length - 1].replace(/^\*/, '')
    if (file === filename && /^[0-9a-f]{64}$/.test(hash)) {
      return hash
    }
  }
  return null
}

export function sha256Buffer(buffer) {
  return createHash('sha256').update(buffer).digest('hex')
}
