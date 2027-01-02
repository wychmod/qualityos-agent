import { mkdirSync, renameSync, writeFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { parseSha256Sum, resolveInstallHome, sha256Buffer } from '../lib/runtime.mjs'

if (process.env.QUALITYOS_SKIP_DOWNLOAD === '1') {
  process.exit(0)
}

const here = dirname(fileURLToPath(import.meta.url))
const pkg = JSON.parse(
  await import('node:fs').then((fs) => fs.readFileSync(resolve(here, '../package.json'), 'utf8')),
)
const repo = process.env.QUALITYOS_UPDATE_REPO || 'wychmod/qualityos-agent'
const tag = `v${pkg.version}`
const apiUrl = `https://api.github.com/repos/${repo}/releases/tags/${tag}`

async function main() {
  const home = resolveInstallHome()
  const releasesDir = join(home, 'lib', 'releases')
  mkdirSync(releasesDir, { recursive: true })

  const metaResp = await fetch(apiUrl, {
    headers: { Accept: 'application/vnd.github+json', 'User-Agent': 'qualityos-npm-installer' },
  })
  if (!metaResp.ok) {
    console.warn(`[QualityOS] 跳过 postinstall 预下载（Release ${tag} 尚未发布，HTTP ${metaResp.status}）。`)
    return
  }
  const release = await metaResp.json()
  const assets = Array.isArray(release.assets) ? release.assets : []
  const jarAsset = assets.find((a) => /^qualityos-boot-.*\.jar$/.test(a.name))
  const sumsAsset = assets.find((a) => a.name === 'SHA256SUMS')
  if (!jarAsset || !sumsAsset) {
    console.warn(`[QualityOS] Release ${tag} 缺少 JAR 或 SHA256SUMS，跳过预下载。`)
    return
  }

  const sumsText = await (await fetch(sumsAsset.browser_download_url)).text()
  const expectedSha = parseSha256Sum(sumsText, jarAsset.name)
  if (!expectedSha) {
    throw new Error(`SHA256SUMS 缺少 ${jarAsset.name} 校验和`)
  }

  const jarBuf = Buffer.from(await (await fetch(jarAsset.browser_download_url)).arrayBuffer())
  const actualSha = sha256Buffer(jarBuf)
  if (actualSha !== expectedSha) {
    throw new Error(`SHA-256 校验失败（期望 ${expectedSha}，实际 ${actualSha}）`)
  }

  const targetJar = join(releasesDir, `qualityos-boot-${pkg.version}.jar`)
  const tmpJar = `${targetJar}.tmp`
  writeFileSync(tmpJar, jarBuf)
  renameSync(tmpJar, targetJar)
  writeFileSync(join(home, 'lib', 'current.txt'), `releases/qualityos-boot-${pkg.version}.jar\n`, 'utf8')
  console.log(`[QualityOS] 已下载并校验 ${jarAsset.name} -> ${targetJar}`)
}

main().catch((err) => {
  console.warn(`[QualityOS] postinstall 警告：${err.message}`)
})
