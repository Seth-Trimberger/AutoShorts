import test from 'node:test'
import assert from 'node:assert/strict'
import { captionBody, creditedCaption, suggest } from '../src/metadata.js'

const story = { title: 'A story', content: 'An original story.' }
const credit = 'Gameplay by Example — https://example.com/run'

for (const platform of ['YouTube', 'Instagram', 'TikTok']) {
  test(platform + ' credits the full video once, including a reopened plan', () => {
    const { title, caption } = suggest(story, platform)
    assert.equal(title, story.title)
    assert.doesNotMatch(caption, /Part [0-9]/)
    const saved = creditedCaption(caption, credit)
    assert.equal(saved, caption + '\n\n' + credit)
    assert.equal(captionBody(saved, credit), caption)
    assert.equal(creditedCaption(saved, credit), saved)
    assert.equal(creditedCaption(caption, null), caption)
  })
}

test('credit remains when the editable caption is cleared', () => {
  assert.equal(creditedCaption('  ', credit), credit)
  assert.equal(captionBody(credit, credit), '')
})
