/**
 * Q04 多模态前端回归：403 交互回退必须保留本轮附图，上传接口透传 detailLevel / altText，且零 v-html。
 *
 * <p>沿用仓库的 Node 原生测试：页面/API 源码用文本断言，避免为单页引入额外测试框架。
 */
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { test } from 'node:test'

const here = dirname(fileURLToPath(import.meta.url))
const frontendRoot = resolve(here, '..')

test('403 回退为非交互运行时仍携带 mediaIds，不静默丢图', () => {
  const source = readFileSync(resolve(frontendRoot, 'src/pages/SessionsPage.vue'), 'utf8')
  const fallback = source.slice(source.indexOf('async function streamInteractiveRun'))
  const fallbackCall = fallback.slice(fallback.indexOf('interactive: false') - 80)
  assert.ok(fallback.includes('interactive: false'), '应存在非交互回退调用')
  const optionsStart = fallbackCall.indexOf('{')
  const optionsEnd = fallbackCall.indexOf('}', optionsStart)
  assert.ok(optionsStart >= 0 && optionsEnd > optionsStart, '应能解析回退调用的选项对象')
  const options = fallbackCall.slice(optionsStart, optionsEnd + 1)
  assert.match(options, /interactive:\s*false/)
  assert.match(options, /mediaIds\b/, '回退调用必须传 mediaIds')
})

test('上传接口透传 detailLevel 与 altText', () => {
  const source = readFileSync(resolve(frontendRoot, 'src/api/media.ts'), 'utf8')
  assert.match(source, /form\.append\('detailLevel', options\.detailLevel\)/)
  assert.match(source, /form\.append\('altText', options\.altText\)/)
})

test('多模态前端源码不含 v-html', () => {
  for (const relative of ['src/pages/SessionsPage.vue', 'src/api/media.ts']) {
    const source = readFileSync(resolve(frontendRoot, relative), 'utf8')
    assert.equal(/v-html\s*=/.test(source), false, `${relative} 不得使用 v-html`)
  }
})
