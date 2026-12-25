import React, { useEffect, useState } from 'react'
import {
  Instagram,
  Youtube,
  ExternalLink,
  Check,
  CalendarDays,
  ChevronLeft,
  ChevronRight,
} from 'lucide-react'
import { api } from './api'
import { publicationLabel, publicationTime } from './publishing'

const outcomes = {
  connected: 'Channel connected. Publishing remains under your control.',
  expired: 'Authorization expired. Start YouTube setup again.',
  cancelled: 'Authorization cancelled.',
  permissions: 'Allow upload and channel lookup, then try again.',
  channel: 'Create your YouTube channel first.',
  failed: 'Connection failed. Check the YouTube Data API, channel and app permissions.',
}

export function Connections({ data, run, busy }) {
  const [open, show] = useState('')
  const [username, name] = useState('TheStoryMinuteDaily')
  const [accountId, setAccountId] = useState('')
  const [token, secret] = useState('')
  const config = data.accounts
  const result = outcomes[location.hash.split('/')[1]]
  function instagram(e) {
    e.preventDefault()
    run(async () => {
      await api('accounts/instagram', 'POST', { username, accountId, token })
      show('')
      secret('')
    }, 'Instagram profile verified')
  }
  async function authorizeGoogle(client) {
    const response = await api('accounts/youtube', 'POST', {
      installed: { client_id: client.client_id, client_secret: client.client_secret },
    })
    location.assign(response.url)
  }
  function googleManual(e) {
    e.preventDefault()
    const form = e.currentTarget
    const client = {
      client_id: form.elements.namedItem('google-client-id').value.trim(),
      client_secret: form.elements.namedItem('google-client-secret').value.trim(),
    }
    form.reset()
    run(() => authorizeGoogle(client))
  }
  function google(file) {
    if (!file) return
    run(async () => {
      if (file.size > 32768) throw new Error('Choose the desktop OAuth client JSON download.')
      let client
      try {
        client = JSON.parse(await file.text()).installed
      } catch {}
      if (!client) throw new Error('Choose a Google Desktop app client JSON file.')
      await authorizeGoogle(client)
    })
  }
  return (
    <section className="panel connections">
      <h2>Connected accounts</h2>
      <p>
        {config.enabled
          ? 'One approval in Library sends to all connected accounts. Studio retries temporary failures up to twice per platform when safe.'
          : 'Direct publishing is off. You can connect accounts and export video packages.'}
      </p>
      {result && <p role="status">{result}</p>}
      {['YouTube', 'Instagram', 'TikTok'].map((provider) => {
        const account = config[provider]
        const yt = provider === 'YouTube'
        return (
          <React.Fragment key={provider}>
            <div className="row">
              {yt ? (
                <Youtube />
              ) : provider === 'Instagram' ? (
                <Instagram />
              ) : (
                <span className="musicnote">♪</span>
              )}
              <div className="grow">
                <strong>{provider}</strong>
                <small>
                  {account
                    ? account.label || (account.configured ? 'Configured on server' : 'Not connected')
                    : data.platforms[provider] ? 'Configured on server' : 'Manual export and tracking'}
                </small>
              </div>
              {account?.saved && (
                <button
                  disabled={busy}
                  onClick={() => {
                    if (
                      confirm('Remove the locally saved connection? Revoke provider access separately.')
                    )
                      run(() => api('accounts/' + provider, 'DELETE'), 'Local credentials removed')
                  }}
                >
                  Disconnect
                </button>
              )}
              {account && !account.saved && (
                <button
                  onClick={() => {
                    secret('')
                    show(open === provider ? '' : provider)
                  }}
                >
                  {open === provider ? 'Close' : 'Set up'}
                </button>
              )}
            </div>
            {open === provider && (
              <div className="setup">
                {!config.local || location.hostname !== '127.0.0.1' ? (
                  <p>Use the local studio at 127.0.0.1 or configure credentials on the server.</p>
                ) : yt ? (
                  <>
                    <p>
                      Sign in with the Google account that owns The Story Minute. Create a Desktop app in
                      Personal mode and enable the YouTube Data API. Choose its JSON file or enter the
                      client details below, then authorize channel lookup and uploads.
                    </p>
                    <a
                      target="_blank"
                      rel="noreferrer"
                      href="https://console.cloud.google.com/auth/overview/personal"
                    >
                      Google Cloud setup <ExternalLink />
                    </a>
                    <label>
                      Desktop client JSON
                      <input
                        type="file"
                        accept=".json"
                        disabled={busy}
                        onChange={(e) => {
                          google(e.target.files[0])
                          e.target.value = ''
                        }}
                      />
                    </label>
                    <details>
                      <summary>Enter client details manually</summary>
                      <form onSubmit={googleManual} autoComplete="off" method="post">
                        <label>
                          Desktop client ID
                          <input id="google-client-id" spellCheck={false} required disabled={busy} />
                        </label>
                        <label>
                          Client secret
                          <input
                            id="google-client-secret"
                            type="password"
                            autoComplete="off"
                            required
                            disabled={busy}
                          />
                        </label>
                        <button className="primary" disabled={busy}>Continue with Google</button>
                      </form>
                    </details>
                  </>
                ) : (
                  <form onSubmit={instagram}>
                    <p>
                      Use your Creator or Business profile. In Meta, open Generate access tokens
                      and grant only profile and publishing access. For Unified Login, copy the
                      Instagram account ID listed beside your username. Leave it blank for older
                      Instagram Login tokens.
                    </p>
                    <a target="_blank" rel="noreferrer" href="https://developers.facebook.com/apps/">
                      Meta developer apps <ExternalLink />
                    </a>
                    <label>
                      Instagram username
                      <input value={username} onChange={(e) => name(e.target.value)} required />
                    </label>
                    <label>
                      Instagram account ID (Unified Login)
                      <input
                        inputMode="numeric"
                        pattern="[0-9]{1,30}"
                        value={accountId}
                        onChange={(e) => setAccountId(e.target.value.trim())}
                      />
                    </label>
                    <label>
                      Instagram access token
                      <input
                        type="password"
                        autoComplete="off"
                        value={token}
                        onChange={(e) => secret(e.target.value)}
                        required
                      />
                    </label>
                    <button disabled={busy} className="primary">
                      Verify and connect
                    </button>
                  </form>
                )}
                <small>
                  Credentials are stored locally in an owner-only file. Keep studio backups private.
                </small>
              </div>
            )}
          </React.Fragment>
        )
      })}
    </section>
  )
}

function key(d) {
  return [d.getFullYear(), d.getMonth() + 1, d.getDate()].join('-')
}
function PublicationStatus({ post }) {
  const [receipt, setReceipt] = useState(null)
  const [check, recheck] = useState(0)
  const { id, status, platform, remoteId } = post
  const supported = status === 'SUBMITTED' && remoteId && ['YouTube', 'Instagram'].includes(platform)
  useEffect(() => {
    if (!supported) return
    let active = true
    let timer
    async function verify(attempt) {
      try {
        const result = await api('publications/' + id + '/receipt')
        if (!active) return
        setReceipt(result)
        if (result.state === 'Processing' && attempt < 5) {
          timer = setTimeout(() => verify(attempt + 1), 30000)
        }
      } catch {
        if (active) setReceipt({ state: 'Could not verify' })
      }
    }
    setReceipt(null)
    verify(0)
    return () => { active = false; clearTimeout(timer) }
  }, [id, supported, check])
  return (
    <>
      <small>
        {new Date(publicationTime(post)).toLocaleString()} ·{' '}
        {supported ? receipt?.state || 'Checking with ' + platform + '…' : publicationLabel(post)}
        {supported && post.attempts > 1 && ' · accepted on attempt ' + post.attempts}
        {post.previousVersion && ' · earlier version'}
      </small>
      {supported && receipt && (
        <div className="receipt">
          {receipt.link && <a href={receipt.link} target="_blank" rel="noopener noreferrer">View on {platform} <ExternalLink /></a>}
          <button type="button" onClick={() => recheck(check + 1)}>Check again</button>
        </div>
      )}
    </>
  )
}

function ReelActions({ post, account, action, allowLink }) {
  const [testMode, setTestMode] = useState(null)
  const path = 'publications/' + post.id
  if (post.status === 'IG_READY') {
    const expires = Date.parse(post.draftReadyAt) + 23 * 3600000
    if (Date.now() >= expires) return <small>Draft expired. Discard it and review the video again.</small>
    return (
      <div className="receipt">
        <button className="primary" onClick={() => {
          if (confirm('Publish “' + post.title + '” publicly on Instagram ' + account +
              ' now with the saved caption? This only publishes the tested Reel.')) {
            action(path + '/instagram-publish', 'POST', { approved: true, testedAt: post.draftReadyAt })
          }
        }}>Publish tested Reel</button>
        <small>Available until {new Date(expires).toLocaleString()}</small>
      </div>
    )
  }
  if (!post.instagramTestable) return null
  if (!testMode) return (
    <div className="receipt">
      <button onClick={() => setTestMode('direct')}>Test Instagram upload</button>
      {allowLink && <button onClick={() => setTestMode('link')}>Test via temporary link</button>}
    </div>
  )
  const hosted = testMode === 'link'
  return (
    <>
      {hosted
        ? <small>Send Meta the saved caption and a temporary Cloudflare link to this video for {account}? Anyone with the link can download the MP4 for up to eight minutes. The test stops before publishing.</small>
        : <small>Send this video and saved caption directly to Meta for {account}? This checks processing without publishing or creating a public link.</small>}
      <div className="receipt">
        <button disabled={hosted && !allowLink} onClick={() => {
          setTestMode(null)
          action(path + '/instagram-test' + (hosted ? '?temporaryLink=true' : ''))
        }}>{hosted ? 'Use link without publishing' : 'Upload without publishing'}</button>
        <button onClick={() => setTestMode(null)}>Cancel</button>
      </div>
    </>
  )
}

export function Calendar({ data, action, view }) {
  const [month, change] = useState(new Date()),
    [day, focus] = useState(null)
  const y = month.getFullYear(),
    m = month.getMonth(),
    now = new Date()
  const events = data.publications
    .filter((p) => p.status !== 'CLOSED')
    .sort((a, b) => Date.parse(publicationTime(b)) - Date.parse(publicationTime(a)))
  const items = events.filter((p) => !day || day === key(new Date(publicationTime(p))))
  const move = (n) => {
    change(new Date(y, m + n, 1))
    focus(null)
  }
  return (
    <section className="panel calendar">
      <div className="sectionHeading">
        <h2>
          <CalendarDays />
          {month.toLocaleString(undefined, { month: 'long', year: 'numeric' })}
        </h2>
        <div className="tools">
          <button aria-label="Previous month" onClick={() => move(-1)}>
            <ChevronLeft />
          </button>
          <button aria-label="Next month" onClick={() => move(1)}>
            <ChevronRight />
          </button>
        </div>
      </div>
      <div className="days">
        {['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'].map((d) => (
          <small key={d}>{d}</small>
        ))}
        {Array.from({ length: new Date(y, m, 1).getDay() }, (_, i) => (
          <span key={'s' + i} />
        ))}
        {Array.from({ length: new Date(y, m + 1, 0).getDate() }, (_, i) => {
          const k = key(new Date(y, m, i + 1))
          const entries = events.filter((p) => key(new Date(publicationTime(p))) === k)
          return (
            <button
              key={k}
              className={day === k ? 'picked' : key(now) === k ? 'today' : ''}
              onClick={() => focus(day === k ? null : k)}
            >
              {i + 1}
              <span>
                {[...new Set(entries.map((e) => e.platform))].map((p) => (
                  <i key={p} title={p} className={p} />
                ))}
              </span>
            </button>
          )
        })}
      </div>
      <small>Times use {Intl.DateTimeFormat().resolvedOptions().timeZone}. Select a day to filter.</small>
      <div className="sectionHeading">
        <h2>{day ? 'Selected day' : 'Publishing history'}</h2>
        {day && <button onClick={() => focus(null)}>All dates</button>}
      </div>
      {!items.length && <p>Open a video in Library to plan a post or record one you’ve published.</p>}
      {items.map((p) => {
        const planned = p.status === 'MANUAL_PLAN'
        const removal = p.retryAt
          ? ['Cancel retry', 'Stop automatic retries for this upload on ' + p.platform + '?']
          : ({
              CHECK_ACCOUNT: ['Clear hold', 'Have you checked for an existing upload? Clearing the hold lets you approve a new upload in Library.'],
              IG_READY: ['Discard draft', 'Remove this draft from Studio without publishing it? The unpublished container will expire on Instagram.'],
              IG_TEST_FAILED: ['Clear test', 'Clear this test and allow a new review from Library?'],
              FAILED: ['Allow new attempt', 'Remove this failed entry so you can review and publish again in Library?'],
              POSTED_MANUALLY: ['Undo', 'Remove the tracking entry? The remote post will stay online.'],
              MANUAL_PLAN: ['Cancel', 'Cancel this manual plan?'],
              SCHEDULED: ['Cancel', 'Cancel this scheduled upload?'],
            })[p.status]
        const story = data.stories.find((s) => s.id === p.storyId)
        const canOpen = planned && story && (story.parts ?? 1) === 1 && p.part === 1
        return (
          <article key={p.id} className="row">
            <i className={p.platform} />
            <div className="grow">
              <strong>
                {p.platform} · {p.title}
              </strong>
              <PublicationStatus post={p} />
              {p.message && <small>{p.instagramTestable && p.status === 'CHECK_ACCOUNT'
                ? 'Meta rejected the file during processing (2207077). Test a new Instagram copy before publishing.'
                : p.message}</small>}
              {p.caption && (
                <details>
                  <summary>Saved caption</summary>
                  <p>{p.caption}</p>
                </details>
              )}
              {p.platform === 'Instagram' && data.platforms.Instagram && (
                <ReelActions key={p.status} post={p} account={data.accounts.Instagram?.label || 'on the connected account'}
                  allowLink={data.accounts?.temporaryReelLink} action={action} />
              )}
            </div>
            {canOpen && (
              <button onClick={() => view({ ...story, plan: p })}>Open</button>
            )}
            {canOpen && (
              <button
                onClick={() => {
                  if (confirm('Already posted this video manually?'))
                    action('publications/' + p.id + '/posted')
                }}
              >
                <Check />
                Posted
              </button>
            )}
            {removal && (
              <button type="button" onClick={() => {
                if (confirm(removal[1])) action('publications/' + p.id, 'DELETE')
              }}>
                {removal[0]}
              </button>
            )}
          </article>
        )
      })}
    </section>
  )
}
