import test from 'node:test'
import assert from 'node:assert/strict'
import { publicationLabel, publicationTime, publishingTargets, reviewPosts } from '../src/publishing.js'

const story = { id: 1, title: 'My video', content: 'A story.', backgroundCredit: 'Credit' }
const platforms = { Instagram: true, TikTok: false, YouTube: true }
const accounts = { YouTube: { label: 'Channel' }, Instagram: { label: '@profile' } }

test('one review covers every enabled account with independent text and automatic credits', () => {
  const { pending } = publishingTargets(story, { platforms, publications: [] })
  assert.deepEqual(pending, ['YouTube', 'Instagram'])
  const drafts = { YouTube: { kids: false }, Instagram: { caption: 'My Reel\n\nCredit' } }
  const [yt, ig] = reviewPosts(story, pending, accounts, drafts)
  assert.equal(yt.accountLabel, 'Channel')
  assert.equal(yt.privacy, 'public')
  assert.equal(yt.kids, false)
  assert.match(yt.caption, /#Shorts.*\n\nCredit$/)
  assert.equal(ig.accountLabel, '@profile')
  assert.equal(ig.caption, 'My Reel\n\nCredit')
  assert.equal(ig.privacy, undefined)
})

test('tracked destinations stay out of the next submission until cleared', () => {
  for (const status of ['SENDING', 'SCHEDULED', 'CHECK_ACCOUNT', 'FAILED', 'SUBMITTED', 'MANUAL_PLAN', 'POSTED_MANUALLY']) {
    const publications = [
      { storyId: 1, platform: 'YouTube', status },
      { storyId: 1, platform: 'Instagram', status: 'CLOSED' },
      { storyId: 2, platform: 'Instagram', status: 'SUBMITTED' },
    ]
    assert.deepEqual(publishingTargets(story, { platforms, publications }).pending, ['Instagram'])
  }
})

test('a new edit includes earlier destinations and a newly enabled creator', () => {
  const publications = [{ storyId: 1, platform: 'YouTube', status: 'SUBMITTED', previousVersion: true }]
  const { pending, revised } = publishingTargets(story, { platforms: { ...platforms, TikTok: true }, publications })
  assert.deepEqual(revised, ['YouTube'])
  assert.deepEqual(pending, ['YouTube', 'Instagram', 'TikTok'])
  assert.equal(reviewPosts(story, pending, accounts, {}, { creator_username: 'test' })[2].creator, 'test')
})

test('a retry stays tracked and moves to the next attempt time on the calendar', () => {
  const retry = { storyId: 1, platform: 'Instagram', status: 'SCHEDULED', attempts: 1,
    scheduledAt: '2026-12-24T23:59:30Z', retryAt: '2026-12-25T00:00:30Z' }
  assert.equal(publicationTime(retry), retry.retryAt)
  assert.equal(publicationLabel(retry), 'Retry 1 of 2 scheduled')
  assert.deepEqual(publishingTargets(story, { platforms, publications: [retry] }).pending, ['YouTube'])
  assert.equal(publicationLabel({ status: 'SENDING', attempts: 3 }), 'Retry 2 of 2 in progress')
  assert.equal(publicationLabel({ status: 'FAILED', attempts: 3 }), 'Failed after 3 attempts')
  assert.equal(publicationTime({ ...retry, retryAt: null }), retry.scheduledAt)
  assert.equal(publicationLabel({ status: 'CHECK_ACCOUNT' }), 'check account')
})

test('Instagram tests stay separate from publication and keep YouTube out of the retry', () => {
  for (const status of ['IG_TESTING', 'IG_READY', 'IG_TEST_FAILED']) {
    const draft = { storyId: 1, platform: 'Instagram', status }
    assert.match(publicationLabel(draft), /unpublished/)
    const youtube = { storyId: 1, platform: 'YouTube', status: 'SUBMITTED' }
    assert.deepEqual(publishingTargets(story, { platforms, publications: [draft, youtube] }).pending, [])
  }
})
