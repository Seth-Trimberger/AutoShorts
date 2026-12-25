import assert from 'node:assert/strict'
import test from 'node:test'
import React from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { transformWithEsbuild } from 'vite'
import { readFile } from 'node:fs/promises'
import { createRequire } from 'node:module'

const source = await readFile(new URL('../src/ElevenLabs.jsx', import.meta.url), 'utf8')
const { code } = await transformWithEsbuild(source, 'ElevenLabs.jsx', { format: 'cjs' })
const mod = { exports: {} }
const load = createRequire(import.meta.url)
new Function('module', 'require', 'location', code)(
  mod,
  (path) => path === './api' ? { api: () => assert.fail('No automatic API calls') } : load(path),
  { hostname: '127.0.0.1' },
)

function render(local, saved, server) {
  const accounts = { local, elevenLabs: { saved, server } }
  return renderToStaticMarkup(React.createElement(mod.exports.default, { accounts }))
}

test('only local Studio has a masked setup form', () => {
  assert.match(render(true, false, false), /type="password"/)
  assert.match(render(true, false, false), /Save key/)
  assert.doesNotMatch(render(false, false, false), /<input/)
  assert.match(render(false, false, false), /ELEVENLABS_API_KEY/)
})

test('configured keys stay hidden and usage is checked on demand', () => {
  assert.match(render(true, true, false), /Remove local key/)
  assert.match(render(true, true, false), /Check plan and usage/)
  assert.doesNotMatch(render(true, true, false), /<input/)
  assert.doesNotMatch(render(true, false, true), /<input|Remove local key/)
})
