/**
 * Q11（076-vue-console-ui-redesign）设计系统与视觉门禁自动化测试：
 * 1. 零裸写色值门禁（除 src/styles/tokens/** 外，禁止 #hex / rgb() / rgba()）
 * 2. WCAG 2.1 AA 对比度门禁（Light & Dark 主题全部关键前景/背景对 ≥ 4.5:1）
 * 3. 零旧品牌残留门禁（禁止 sable-forge / SableOS / CORE STAGE）
 * 4. 零外部 CDN 门禁（index.html 与 src/** 禁止 http(s):// 外链样式/字体/脚本）
 * 5. 双主题切换与 ⌘K 命令面板过滤逻辑单元测试
 */
import assert from 'node:assert/strict'
import { readdirSync, readFileSync, statSync } from 'node:fs'
import { dirname, join, relative, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { test } from 'node:test'

import { resolveTheme } from '../src/composables/useTheme.ts'
import { filterCommands } from '../src/composables/useCommandPalette.ts'

const here = dirname(fileURLToPath(import.meta.url))
const frontendRoot = resolve(here, '..')
const srcRoot = resolve(frontendRoot, 'src')

function walkFiles(dir, exts, out = []) {
  for (const entry of readdirSync(dir)) {
    const full = join(dir, entry)
    const st = statSync(full)
    if (st.isDirectory()) {
      walkFiles(full, exts, out)
    } else if (exts.some((ext) => entry.endsWith(ext))) {
      out.push(full)
    }
  }
  return out
}

function parseTokens(cssPath) {
  const text = readFileSync(cssPath, 'utf8')
  const map = {}
  for (const match of text.matchAll(/(--qos-[a-z0-9-]+)\s*:\s*([^;]+);/g)) {
    map[match[1]] = match[2].trim()
  }
  return map
}

function hexToRgb(hex) {
  const clean = hex.replace('#', '').trim()
  const full =
    clean.length === 3
      ? clean
          .split('')
          .map((c) => c + c)
          .join('')
      : clean
  return [
    parseInt(full.slice(0, 2), 16),
    parseInt(full.slice(2, 4), 16),
    parseInt(full.slice(4, 6), 16),
  ]
}

function relativeLuminance(hex) {
  const [r, g, b] = hexToRgb(hex).map((c) => {
    const s = c / 255
    return s <= 0.03928 ? s / 12.92 : ((s + 0.055) / 1.055) ** 2.4
  })
  return 0.2126 * r + 0.7152 * g + 0.0722 * b
}

function contrastRatio(hexA, hexB) {
  const l1 = relativeLuminance(hexA)
  const l2 = relativeLuminance(hexB)
  const lighter = Math.max(l1, l2)
  const darker = Math.min(l1, l2)
  return (lighter + 0.05) / (darker + 0.05)
}

test('Q11 门禁 1：除 src/styles/tokens/** 外，全站 CSS 与 Vue 文件零裸写色值', () => {
  const files = walkFiles(srcRoot, ['.vue', '.css']).filter((file) => {
    const rel = relative(srcRoot, file).replace(/\\/g, '/')
    return !rel.startsWith('styles/tokens/')
  })
  assert.ok(files.length > 20, '应扫描到全部前端样式与组件文件')

  const violations = []
  for (const file of files) {
    const rel = relative(srcRoot, file).replace(/\\/g, '/')
    const lines = readFileSync(file, 'utf8').split(/\r?\n/)
    lines.forEach((line, idx) => {
      if (/#([0-9a-fA-F]{3,8})\b|rgba?\(/.test(line)) {
        violations.push(`${rel}:${idx + 1}: ${line.trim()}`)
      }
    })
  }
  assert.deepEqual(violations, [], `发现未令牌化的裸写色值:\n${violations.join('\n')}`)
})

test('Q11 门禁 2：Light 与 Dark 主题核心语义色彩对均满足 WCAG 2.1 AA（≥ 4.5:1）且禁用纯黑', () => {
  const light = parseTokens(resolve(srcRoot, 'styles/tokens/semantic-light.css'))
  const dark = parseTokens(resolve(srcRoot, 'styles/tokens/semantic-dark.css'))

  // 禁止 #000 / #000000 纯黑画布或表面
  assert.notEqual(dark['--qos-bg-canvas'].toLowerCase(), '#000000')
  assert.notEqual(dark['--qos-surface-1'].toLowerCase(), '#000000')
  assert.notEqual(dark['--qos-bg-canvas'].toLowerCase(), '#000')

  const lightPairs = [
    ['--qos-text-primary', '--qos-bg-canvas'],
    ['--qos-text-primary', '--qos-surface-1'],
    ['--qos-text-secondary', '--qos-surface-1'],
    ['--qos-text-muted', '--qos-surface-1'],
    ['--qos-text-inverse', '--qos-brand-btn-bg'],
    ['--qos-brand', '--qos-surface-1'],
    ['--qos-signal-pass', '--qos-surface-1'],
    ['--qos-signal-fail', '--qos-surface-1'],
    ['--qos-signal-warn', '--qos-surface-1'],
    ['--qos-signal-ai', '--qos-surface-1'],
    ['--qos-signal-info', '--qos-surface-1'],
  ]

  for (const [fg, bg] of lightPairs) {
    const ratio = contrastRatio(light[fg], light[bg])
    assert.ok(ratio >= 4.5, `Light ${fg}(${light[fg]}) on ${bg}(${light[bg]}) = ${ratio.toFixed(2)} < 4.5`)
  }

  const darkPairs = [
    ['--qos-text-primary', '--qos-bg-canvas'],
    ['--qos-text-primary', '--qos-surface-1'],
    ['--qos-text-secondary', '--qos-surface-1'],
    ['--qos-text-muted', '--qos-surface-1'],
    ['--qos-text-inverse', '--qos-brand-btn-bg'],
    ['--qos-brand', '--qos-surface-1'],
    ['--qos-signal-pass', '--qos-surface-1'],
    ['--qos-signal-fail', '--qos-surface-1'],
    ['--qos-signal-warn', '--qos-surface-1'],
    ['--qos-signal-ai', '--qos-surface-1'],
    ['--qos-signal-info', '--qos-surface-1'],
  ]

  for (const [fg, bg] of darkPairs) {
    const ratio = contrastRatio(dark[fg], dark[bg])
    assert.ok(ratio >= 4.5, `Dark ${fg}(${dark[fg]}) on ${bg}(${dark[bg]}) = ${ratio.toFixed(2)} < 4.5`)
  }
})

test('Q11 门禁 3：零旧品牌残留（sable-forge / SableOS / CORE STAGE）', () => {
  const files = [
    resolve(frontendRoot, 'index.html'),
    ...walkFiles(srcRoot, ['.vue', '.ts', '.css']),
  ]
  const violations = []
  for (const file of files) {
    const content = readFileSync(file, 'utf8')
    if (/sable-forge|SableOS|CORE STAGE/.test(content)) {
      violations.push(relative(frontendRoot, file))
    }
  }
  assert.deepEqual(violations, [], `发现旧品牌残留: ${violations.join(', ')}`)
})

test('Q11 门禁 4：index.html 与样式零外部 CDN 请求', () => {
  const html = readFileSync(resolve(frontendRoot, 'index.html'), 'utf8')
  assert.equal(/https?:\/\//i.test(html), false, 'index.html 禁止包含外部 http(s):// 资源链接')

  const cssFiles = walkFiles(srcRoot, ['.css'])
  for (const file of cssFiles) {
    const text = readFileSync(file, 'utf8')
    assert.equal(/@import\s+['"]?https?:\/\//i.test(text), false, `${file} 禁止远程 @import`)
    assert.equal(/url\(\s*['"]?https?:\/\//i.test(text), false, `${file} 禁止远程 url()`)
  }
})

test('useTheme 与 useCommandPalette 核心纯函数行为正确', () => {
  assert.equal(resolveTheme('light', true), 'light')
  assert.equal(resolveTheme('dark', false), 'dark')
  assert.equal(resolveTheme('system', true), 'dark')
  assert.equal(resolveTheme('system', false), 'light')

  const sample = [
    { id: 'nav-evals', group: 'nav', label: 'Agent 评测', keywords: ['eval', 'gate'], action: () => {} },
    { id: 'nav-wf', group: 'nav', label: '工作流', keywords: ['workflow', 'pipeline'], action: () => {} },
  ]
  assert.equal(filterCommands(sample, '').length, 2)
  assert.equal(filterCommands(sample, 'eval').length, 1)
  assert.equal(filterCommands(sample, 'pipeline')[0].id, 'nav-wf')
  assert.equal(filterCommands(sample, 'nonexistent').length, 0)
})
