import React, { useEffect, useState } from 'react'
import { api } from './api'
import { captionBody, creditedCaption } from './metadata'
import { destinations, draftFor, publicationLabel, publishingTargets, reviewPosts } from './publishing'
import { Check, Copy, Download, Instagram, Send, Youtube } from 'lucide-react'

const names = new Intl.ListFormat('en', { type: 'conjunction' })

function PostFields({ platform, post, direct, change, credit, creator }) {
  const yt = platform === 'YouTube'
  return (
    <>
      {(!direct || yt) && (
        <label>
          {direct ? 'YouTube title' : 'Title'}
          <input required maxLength={100} value={post.title} onChange={(e) => change({ title: e.target.value })} />
        </label>
      )}
      <label>
        {direct && platform + ' '}{yt ? 'description' : 'caption'}
        <textarea
          rows={3}
          maxLength={2200 - (credit ? credit.length + 2 : 0)}
          value={post.caption}
          onChange={(e) => change({ caption: captionBody(e.target.value, credit) })}
        />
      </label>
      {direct && yt && (
        <div className="fields">
          <label>
            YouTube visibility
            <select value={post.privacy} onChange={(e) => change({ privacy: e.target.value })}>
              {['private', 'unlisted', 'public'].map((v) => <option key={v}>{v}</option>)}
            </select>
          </label>
          <label>
            Made for kids?
            <select required value={post.kids ?? ''}
              onChange={(e) => change({ kids: e.target.value === '' ? null : e.target.value === 'true' })}>
              <option value="">Choose</option>
              <option value="false">No</option>
              <option value="true">Yes</option>
            </select>
          </label>
        </div>
      )}
      {direct && platform === 'TikTok' && creator && (
        <label>
          TikTok visibility · Comments, Duet and Stitch off
          <select required value={post.privacy || ''} onChange={(e) => change({ privacy: e.target.value })}>
            <option value="">Choose</option>
            {creator.privacy_level_options?.map((v) => <option key={v}>{v}</option>)}
          </select>
        </label>
      )}
    </>
  )
}

export default function Publish({ story, duration, data, run, navigate, busy }) {
  const { plan, backgroundCredit: credit } = story
  const review = data.attributions?.[story.renderedBackground]?.review
  const { connected, pending, tracked, revised } = publishingTargets(story, data)
  const [direct, mode] = useState(!plan && connected.length > 0)
  const [platform, select] = useState(plan?.platform || destinations.find((p) => !data.platforms[p]) || 'YouTube')
  const [drafts, save] = useState(
    plan ? { [plan.platform]: { title: plan.title, caption: captionBody(plan.caption, credit) } } : {},
  )
  const [approval, approve] = useState(null)
  const [copied, copy] = useState(false)
  const [time, setTime] = useState('')
  const [creator, setCreator] = useState(null)
  const needsCreator = direct && pending.includes('TikTok')
  useEffect(() => {
    if (!needsCreator) return
    let active = true
    setCreator(null)
    api('tiktok').then((info) => {
      if (active) setCreator(info?.creator_username && info.privacy_level_options?.length ? info : false)
    }).catch(() => { if (active) setCreator(false) })
    return () => { active = false }
  }, [needsCreator])
  const tooLong = creator?.max_video_post_duration_sec && duration > creator.max_video_post_duration_sec
  const posts = reviewPosts(story, pending, data.accounts, drafts, creator)
  const signature = JSON.stringify([story.id, story.videoPath, posts, time])
  const approved = approval === signature
  const ready = posts.every((p) => p.title.trim() &&
    (p.platform !== 'YouTube' || p.kids != null) &&
    (p.platform !== 'TikTok' || (!tooLong && creator?.privacy_level_options?.includes(p.privacy))))
  const canSubmit = !busy && duration && (direct ? pending.length && approved && ready : !tracked[platform])
  const editing = direct ? pending : [platform]
  const earlier = editing.filter((name) => revised.includes(name))
  const manual = draftFor(story, platform, drafts)
  const caption = creditedCaption(manual.caption, credit)
  const switchView = (live, name) => {
    mode(live)
    select(name)
    setTime('')
    approve(null)
    copy(false)
  }
  const copyText = (text, kind) =>
    run(async () => {
      await navigator.clipboard.writeText(text)
      copy(kind)
    })
  function download() {
    run(async () => {
      const response = await fetch('/api/exports', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'X-AutoShorts': '1' },
        body: JSON.stringify({ storyId: story.id, title: manual.title, caption, version: story.videoPath }),
      })
      if (!response.ok) throw new Error('Unable to package this video. Reopen it and try again.')
      const href = URL.createObjectURL(await response.blob())
      const link = document.createElement('a')
      link.href = href
      link.download = platform + '-' + story.id + '.zip'
      link.click()
      setTimeout(() => URL.revokeObjectURL(href), 60000)
    })
  }
  function submit(e) {
    e.preventDefault()
    if (!canSubmit) return
    if (!direct && !time && !confirm('Already posted this video to ' + platform + '? This only updates your history.')) return
    run(async () => {
      const scheduledAt = time ? new Date(time).toISOString() : null
      if (scheduledAt && Date.parse(scheduledAt) <= Date.now()) throw new Error('Choose a time in the future.')
      const { id: storyId, videoPath: version } = story
      if (direct) {
        await api('publications/all', 'POST', { storyId, version, approved, scheduledAt, posts })
      } else {
        await api('publications/manual', 'POST', { version, post: { ...manual, caption, platform, storyId, scheduledAt } })
      }
      navigate('Publishing')
    }, direct ? (time ? 'Scheduled for ' : 'Queued for ') + names.format(pending)
      : time ? 'Manual plan saved' : 'Recorded as posted')
  }
  return (
    <form className="publish" onSubmit={submit}>
      {(connected.length > 0 || direct) && (
        <div className="switch destinations" role="group" aria-label="Posting method">
          {[true, false].map((live) => (
            <button type="button" key={String(live)} className={direct === live ? 'selected' : ''}
              aria-pressed={direct === live} onClick={() => switchView(live, platform)}>
              {live ? 'Publish directly' : 'Manual & export'}
            </button>
          ))}
        </div>
      )}
      {!direct && (
        <div className="switch destinations">
          {destinations.map((name) => (
            <button type="button" key={name} aria-pressed={name === platform}
              className={name === platform ? 'selected' : ''} onClick={() => switchView(false, name)}>
              {name}
            </button>
          ))}
        </div>
      )}
      {direct && !connected.length && <small className="warn">Direct publishing is unavailable. Check your connections.</small>}
      {direct && connected.length > 0 && (
        <div className="publish-accounts">
          {connected.map((name) => (
            <div key={name}>
              {name === 'YouTube' ? <Youtube /> : name === 'Instagram' ? <Instagram /> : <span>♪</span>}
              <div className="grow">
                <strong>{name}</strong>
                <small>{name === 'TikTok' ? creator?.creator_username : data.accounts?.[name]?.label}</small>
              </div>
              <small className={tracked[name] ? 'warn' : ''}>
                {tracked[name] ? publicationLabel(tracked[name])
                  : name === 'Instagram' ? 'Public Reel' : draftFor(story, name, drafts).privacy}
              </small>
            </div>
          ))}
        </div>
      )}
      {direct && pending.includes('Instagram') && data.accounts?.temporaryReelLink && (
        <small>Instagram may fetch the approved MP4 through a temporary Cloudflare link during upload or retry. Anyone with the link can access the file until processing ends.</small>
      )}
      {(direct ? connected : [platform]).some((name) => tracked[name]) && (
        <div className="tools">
          <small>Already tracked destinations will be skipped.</small>
          <button type="button" onClick={() => navigate('Publishing')}>View history</button>
        </div>
      )}
      {earlier.length > 0 && (
        <small className="warn">
          An earlier version was posted to {names.format(earlier)}. Publishing this edit creates a separate post.
        </small>
      )}
      {editing.map((name) => (
        <PostFields key={name} platform={name} post={draftFor(story, name, drafts)} direct={direct}
          credit={credit} creator={creator} change={(patch) => {
            approve(null)
            copy(false)
            save({ ...drafts, [name]: { ...drafts[name], ...patch } })
          }} />
      ))}
      {needsCreator && (!creator || tooLong) && (
        <small className="warn">{creator === null ? 'Checking TikTok settings…'
          : tooLong ? 'This full video exceeds the TikTok duration limit.' : 'Could not verify TikTok. Check your connection.'}</small>
      )}
      {credit && editing.length > 0 && (
        <div className="credit">
          <strong>{direct ? 'Credit included on every destination' : 'Credit included in the export'}</strong>
          <small>{credit}</small>
          {review && <small className="review">{review}</small>}
          <button type="button" onClick={() => copyText(credit, 'credit')}>
            {copied === 'credit' ? <Check /> : <Copy />}
            {copied === 'credit' ? 'Copied' : 'Copy credit for a comment'}
          </button>
        </div>
      )}
      {!direct && (
        <>
          <div className="tools">
            <button type="button" onClick={() => copyText(caption, 'caption')}>
              {copied === 'caption' ? <Check /> : <Copy />}
              {copied === 'caption' ? 'Copied' : 'Copy text'}
            </button>
            <button type="button" disabled={busy} onClick={download}><Download /> Export ZIP</button>
          </div>
          <small>The ZIP includes the MP4, title and caption{credit ? ' plus comment.txt' : ''}. Manual plans only update your calendar.</small>
        </>
      )}
      {(direct ? pending.length > 0 : !tracked[platform]) && (
        <>
          <label>
            {direct ? 'Send now or schedule for later' : 'Plan a manual post (optional)'}
            <input type="datetime-local" value={time} onChange={(e) => { setTime(e.target.value); approve(null) }} />
          </label>
          {direct && (
            <>
              <small>Leave blank to start {pending.length > 1 ? 'all uploads together' : 'the upload'} now. Studio retries temporary failures up to twice per platform when safe.</small>
              <label>
                <input type="checkbox" required checked={approved} onChange={(e) => approve(e.target.checked ? signature : null)} />
                I have the rights and approve sending this video to {names.format(pending)}.
              </label>
            </>
          )}
          <button className="primary" disabled={!canSubmit}>
            {direct ? <Send /> : <Check />}
            {direct ? (time ? 'Schedule on ' : 'Publish to ') + names.format(pending)
              : time ? 'Add to calendar' : 'Mark as posted'}
          </button>
        </>
      )}
    </form>
  )
}
