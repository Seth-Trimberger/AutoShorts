import { creditedCaption, suggest } from './metadata.js'

export const destinations = ['YouTube', 'Instagram', 'TikTok']

export function publicationTime(post) {
  return post.retryAt || post.scheduledAt
}

export function publicationLabel(post) {
  if (post.status === 'IG_TESTING') return 'Testing upload · unpublished'
  if (post.status === 'IG_READY') return 'Ready to publish · unpublished'
  if (post.status === 'IG_TEST_FAILED') return 'Upload test failed · unpublished'
  if (post.status === 'CHECK_ACCOUNT' && post.instagramTestable) return 'Processing failed · unpublished'
  if (post.status === 'SCHEDULED' && post.retryAt) return 'Retry ' + post.attempts + ' of 2 scheduled'
  if (post.status === 'SENDING' && post.attempts > 1) return 'Retry ' + (post.attempts - 1) + ' of 2 in progress'
  if (post.status === 'FAILED') return post.attempts === 1 ? 'Upload failed' : 'Failed after ' + post.attempts + ' attempts'
  return post.status.replaceAll('_', ' ').toLowerCase()
}

export function publishingTargets(story, data) {
  const history = data.publications.filter((p) => p.storyId === story.id && p.status !== 'CLOSED')
  const tracked = Object.fromEntries(history.filter((p) => !p.previousVersion).map((p) => [p.platform, p]))
  const connected = destinations.filter((name) => data.platforms[name])
  const pending = connected.filter((name) => !tracked[name])
  const revised = destinations.filter((name) => !tracked[name] && history.some((p) => p.platform === name))
  return { connected, pending, tracked, revised }
}

export function draftFor(story, platform, drafts) {
  return {
    ...suggest(story, platform),
    ...(platform === 'YouTube' ? { privacy: 'public', kids: null } : {}),
    ...drafts[platform],
  }
}

export function reviewPosts(story, pending, accounts, drafts, creator) {
  return pending.map((platform) => {
    const draft = draftFor(story, platform, drafts)
    return {
      ...draft,
      platform,
      accountLabel: accounts?.[platform]?.label || null,
      caption: creditedCaption(draft.caption, story.backgroundCredit),
      ...(platform === 'TikTok' ? { creator: creator?.creator_username } : {}),
    }
  })
}
