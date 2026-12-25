const topics = [
  [/\b(?:family|parents?|mother|father|sister|brother|wife|husband)\b/i, 'FamilyStories'],
  [/\b(?:boss|job|office|coworker|workplace)\b/i, 'WorkStories'],
  [/\b(?:date|dating|marriage|relationship|boyfriend|girlfriend|wedding)\b/i, 'Relationships'],
  [/\b(?:strange|mystery|ghost|haunted|scared|creepy|disappeared)\b/i, 'Mystery'],
  [/\b(?:dogs?|cats?|ducks?|pets?|puppies|animals?)\b/i, 'AnimalStories'],
  [/\b(?:travel|vacation|trip|ferry|adventure)\b/i, 'Adventure'],
  [/\b(?:friends?|friendship)\b/i, 'Friendship'],
  [/\b(?:school|teacher|student|college)\b/i, 'SchoolStories'],
]
function shorten(text, max) {
  if (text.length <= max) return text
  let snippet = text
    .slice(0, max - 1)
    .replace(/\s+\S*$/, '')
    .trimEnd()
  return snippet.replace(/[\uD800-\uDBFF]$/, '') + '…'
}
export function captionBody(text, credit) {
  if (!credit) return text
  const trimmed = text.trimEnd()
  if (trimmed === credit) return ''
  return trimmed.endsWith('\n' + credit) ? trimmed.slice(0, -credit.length).trimEnd() : text
}

export function creditedCaption(text, credit) {
  if (!credit) return text
  const body = captionBody(text, credit).trimEnd()
  return body ? body + '\n\n' + credit : credit
}

export function suggest(story, platform) {
  const text = story.content.replace(/\s+/g, ' ').trim()
  const first = text.match(/^.+?[.!?](?=\s|$)/u)?.[0] || text
  const heading = (story.title.trim() || first).replace(/[<>]/g, '').replace(/\s+/g, ' ')
  const title = shorten(heading, 100)
  const topicTags = topics
    .filter(([re]) => re.test(heading + ' ' + text))
    .slice(0, 2)
    .map(([, t]) => '#' + t)
  const tags = [
    { YouTube: '#Shorts', Instagram: '#Reels', TikTok: '#StoryTok' }[platform],
    '#Storytime',
    ...topicTags,
  ].join(' ')
  const intro = shorten(first, platform === 'YouTube' ? 210 : 130)
  const description = platform === 'YouTube' ? intro : title + (intro !== heading ? '\n' + intro : '')
  return { title, caption: description + '\n\n' + tags }
}
