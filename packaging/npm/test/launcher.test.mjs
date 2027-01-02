import assert from 'node:assert/strict'
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { test } from 'node:test'

import {
  parseSha256Sum,
  resolveActiveJar,
  resolveInstallHome,
  resolveJavaBinary,
  sha256Buffer,
} from '../lib/runtime.mjs'

test('TC-Q12-05：resolveInstallHome 优先 QUALITYOS_HOME，resolveActiveJar 读取 current.txt 并阻止路径穿越', () => {
  const dir = mkdtempSync(join(tmpdir(), 'qos-npm-test-'))
  try {
    assert.equal(resolveInstallHome({ QUALITYOS_HOME: dir }), dir)

    const releasesDir = join(dir, 'lib', 'releases')
    mkdirSync(releasesDir, { recursive: true })
    const jar = join(releasesDir, 'qualityos-boot-0.2.0.jar')
    writeFileSync(jar, 'fake-jar')
    writeFileSync(join(dir, 'lib', 'current.txt'), 'releases/qualityos-boot-0.2.0.jar\n')
    assert.equal(resolveActiveJar(dir), jar)

    // 路径穿越指针必须被拒绝
    writeFileSync(join(dir, 'lib', 'current.txt'), '../../evil.jar\n')
    assert.equal(resolveActiveJar(dir), null)
  } finally {
    rmSync(dir, { recursive: true, force: true })
  }
})

test('resolveJavaBinary 优先内嵌 JRE，其次 JAVA_HOME，最后回退系统 java', () => {
  const dir = mkdtempSync(join(tmpdir(), 'qos-jre-test-'))
  try {
    assert.equal(resolveJavaBinary(dir, {}, 'linux'), 'java')
    const rtBin = join(dir, 'runtime', 'bin')
    mkdirSync(rtBin, { recursive: true })
    const fakeJava = join(rtBin, 'java')
    writeFileSync(fakeJava, '#!/bin/sh\n')
    assert.equal(resolveJavaBinary(dir, {}, 'linux'), fakeJava)
  } finally {
    rmSync(dir, { recursive: true, force: true })
  }
})

test('parseSha256Sum 与 sha256Buffer 校验精确匹配', () => {
  const payload = Buffer.from('qualityos-release-payload')
  const hash = sha256Buffer(payload)
  const sums = `${hash}  qualityos-boot-0.2.0.jar\n${'0'.repeat(64)} *other.jar\n`
  assert.equal(parseSha256Sum(sums, 'qualityos-boot-0.2.0.jar'), hash)
  assert.equal(parseSha256Sum(sums, 'missing.jar'), null)
})
