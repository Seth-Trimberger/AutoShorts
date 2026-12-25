import assert from 'node:assert/strict'
import test from 'node:test'
import React from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { transformWithEsbuild } from 'vite'
import { readFile } from 'node:fs/promises'
import { createRequire } from 'node:module'

const source = await readFile(new URL('../src/Narrator.jsx', import.meta.url), 'utf8')
const { code } = await transformWithEsbuild(source, 'Narrator.jsx', { format: 'cjs' })
const mod = { exports: {} }
new Function('module', 'require', code)(mod, createRequire(import.meta.url))
const Narrator = mod.exports.default

function render(value, enabled = false) {
  const data = {
    defaultVoice: 'andrew',
    narrators: [
      { name: 'Andrew', id: 'andrew', paid: false, available: true },
      { name: 'Adam', id: 'eleven:adam', paid: true, available: enabled },
    ],
  }
  return renderToStaticMarkup(React.createElement(Narrator, { value, data, onChange() {} }))
}

test('no-key default offers an explicit preview and disables paid voices', () => {
  const markup = render('')
  assert.match(markup, /Default · Andrew/)
  assert.match(markup, /Preview/)
  assert.match(markup, /value="eleven:adam" disabled/)
  assert.doesNotMatch(markup, /<audio/)
  assert.doesNotMatch(render('random'), /Preview/)
})

test('a paid selection discloses preview cost and handles key removal', () => {
  assert.match(render('eleven:adam', true), /credits for the first preview/)
  assert.match(render('eleven:adam'), /Choose an available voice/)
  assert.doesNotMatch(render('eleven:adam'), /Preview/)
})

test('changing a background keeps the narrator heard in the video, including random selections', () => {
  const data = { settings: { voice: 'eleven:sawyer' }, narrators: [{ id: 'ava' }, { id: 'eleven:sawyer' }] }
  for (const requestedVoice of ['random', '', null]) {
    assert.equal(mod.exports.rerenderVoice(data, { requestedVoice, ttsVoice: 'ava', assetStatus: 'COMPLETE' }), 'ava')
  }
  assert.equal(mod.exports.rerenderVoice(data, {
    requestedVoice: 'eleven:sawyer', ttsVoice: 'ava', assetStatus: 'FAILED',
  }), 'eleven:sawyer')
})
