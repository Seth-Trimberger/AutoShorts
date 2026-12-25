import React, { useEffect, useState, useRef } from 'react'
import {
  Plus,
  LayoutDashboard,
  Film,
  ListVideo,
  Settings2,
  Send,
  ArrowUpRight,
  Sparkles,
  Link2,
  FileText,
  Upload,
  Play,
  Pause,
  Clock3,
  Download,
  Trash2,
  RotateCw,
  X,
  ChevronRight,
  SlidersHorizontal,
  Clapperboard,
  MonitorPlay,
  GalleryVerticalEnd,
  Layers,
  Check,
} from 'lucide-react'
import Publish from './Publish'
import ElevenLabs from './ElevenLabs'
import Narrator, { rerenderVoice, selectedVoice, voiceName } from './Narrator'
import { Connections, Calendar } from './Connections'

const pages = {
  'Create a short': Plus,
  Dashboard: LayoutDashboard,
  Queue: ListVideo,
  Library: Film,
  Publishing: Send,
  Settings: Settings2,
}
const active = (s) => ['PENDING', 'RENDERING', 'AUDIO_READY'].includes(s.assetStatus) || s.retryAt
const nice = (s) =>
  (s || '')
    .replace(/_/g, ' ')
    .toLowerCase()
    .replace(/^./, (c) => c.toUpperCase())
const label = (s) => s.replace(/\.[^.]+$/, '').replace(/^upload-\w+-/, '')
const videoUrl = (id) => '/api/videos/' + id
const hasFullVideo = (story) => story.videoPath && (story.parts ?? 1) === 1
const date = (s) => (s ? new Date(s).toLocaleString() : '')
const bgSrc = (name) => '/api/backgrounds/' + encodeURIComponent(name)

import { api } from './api'

export default function App() {
  const [data, setData] = useState(),
    [page, go] = useState(() => {
      if (location.hash === '#elevenlabs') return 'Settings'
      return location.hash.startsWith('#accounts') ? 'Publishing' : 'Create a short'
    }),
    [error, fail] = useState(''),
    [offline, disconnect] = useState(false)
  const [busy, setBusy] = useState(false),
    [notice, notify] = useState(''),
    [watch, view] = useState(),
    [editing, edit] = useState()
  const [draft, setDraft] = useState({ text: '', url: '', mode: 'text' }),
    [custom, setCustom] = useState(null)
  const refresh = async () => {
    try {
      const [status, accounts] = await Promise.all([api('status'), api('accounts')])
      setData({ ...status, accounts })
      disconnect(false)
    } catch {
      disconnect(true)
    }
  }
  useEffect(() => {
    refresh()
    const timer = setInterval(refresh, 5000)
    return () => clearInterval(timer)
  }, [])
  useEffect(() => {
    if (notice) {
      const t = setTimeout(() => notify(''), 4000)
      return () => clearTimeout(t)
    }
  }, [notice])
  async function run(task, message) {
    setBusy(true)
    fail('')
    try {
      await task()
      await refresh()
      if (message) notify(message)
    } catch (e) {
      fail(e.message)
    } finally {
      setBusy(false)
    }
  }
  function navigate(p) {
    if (p !== 'Create a short' && editing) {
      edit(null)
      setCustom(null)
    }
    go(p)
    fail('')
    view(null)
    window.scrollTo(0, 0)
  }
  if (!data)
    return (
      <main className="startup">
        {offline
          ? 'Waiting for the AutoShorts server. Check the API and database connection.'
          : 'Opening studio…'}
      </main>
    )
  const { stories, settings, publications } = data
  const queue = data.reddit ? data.queue : []
  const pending = stories.filter(active).length + queue.filter((q) => q.status === 0).length
  const videos = stories.filter(hasFullVideo)
  const config = custom || settings
  const narrator = selectedVoice(data, config.voice)
  function rerender(s) {
    edit(s)
    setCustom({
      ...settings,
      voice: rerenderVoice(data, s),
      background: s.background ?? settings.background,
      fontSize: s.fontSize ?? settings.fontSize,
      margin: s.margin ?? settings.margin,
      color: s.color ?? settings.color,
      crop: s.crop ?? settings.crop,
    })
    navigate('Create a short')
  }
  const batch = !editing && draft.mode === 'batch'
  const batchStories = draft.text
    .split(/^\s*---\s*$/m)
    .map((s) => s.trim())
    .filter(Boolean)
  function submit(e) {
    e.preventDefault()
    run(async () => {
      if (batch) {
        const results = await api('stories/batch', 'POST', { stories: batchStories, options: config })
        const count = results.filter((r) => r.created).length
        setDraft({ text: '', url: '', mode: 'text' })
        setCustom(null)
        navigate('Queue')
        notify(count + ' queued · ' + (results.length - count) + ' already saved')
        return
      }
      const url = draft.mode === 'url'
      const item = editing
        ? await api('stories/' + editing.id + '/render', 'POST', config)
        : await api(url ? 'queue' : 'stories', 'POST', { ...draft, options: config })
      if (!editing) setDraft({ text: '', url: '', mode: 'text' })
      edit(null)
      setCustom(null)
      if (hasFullVideo(item) && item.assetStatus === 'COMPLETE') {
        navigate('Library')
        view(item)
        notify('This story already has a video.')
      } else {
        navigate('Queue')
        notify('Story #' + item.id + ' · ' + nice(item.assetStatus || 'Queued'))
      }
    })
  }
  const action = (path, method = 'POST', body) => run(() => api(path, method, body))
  function remove(s) {
    if (
      confirm(
        'Delete “' + s.title + '” and its current video, audio and caption files? This cannot be undone.',
      )
    )
      run(async () => {
        await api('stories/' + s.id, 'DELETE')
        view(null)
      }, 'Story removed')
  }
  function rows(items) {
    return items.length ? (
      items.map((s) => (
        <article className="row" key={s.id}>
          <span className="tile">
            <Clapperboard />
          </span>
          <div className="grow">
            <strong>{s.title}</strong>
            <small>
              #{s.id} · {voiceName(data, active(s) ? s.requestedVoice : s.ttsVoice || s.requestedVoice)}{' '}
              {s.retryAt ? ' · Retrying ' + date(s.retryAt) : ''}
            </small>
            {s.parts > 1 && <small className="warn">Render again to create a full video.</small>}
            {s.errorMessage && <small className="warn">{s.errorMessage}</small>}
          </div>
          <span className={'pill ' + s.assetStatus}>
            {nice(s.assetStatus === 'AUDIO_READY' ? 'Captioning & assembly' : s.assetStatus)}
          </span>
          {active(s) ? (
            <button onClick={() => action('stories/' + s.id + '/cancel')}>Cancel</button>
          ) : (
            <>
              {hasFullVideo(s) && (
                <button onClick={() => view(s)}>
                  <Play />
                  View
                </button>
              )}
              <button title="Render again" onClick={() => rerender(s)}>
                <RotateCw />
              </button>
              <button title="Delete" onClick={() => remove(s)}>
                <Trash2 />
              </button>
            </>
          )}
        </article>
      ))
    ) : (
      <Empty create={() => navigate('Create a short')} />
    )
  }
  return (
    <div className="layout">
      <aside>
        <div className="brand">
          <span className="mark">
            <Play fill="currentColor" />
          </span>
          AutoShorts
        </div>
        <nav>
          {Object.entries(pages).map(([p, Icon]) => (
            <button
              key={p}
              className={(page === p ? 'chosen ' : '') + (p === 'Create a short' ? 'new' : '')}
              onClick={() => navigate(p)}
            >
              <Icon />
              {p === 'Create a short' ? 'Create' : p}
              {p === 'Queue' && pending > 0 ? <b>{pending}</b> : null}
            </button>
          ))}
        </nav>
        <div className="connection">
          <i className={offline ? 'off' : ''} />
          {offline ? 'Reconnecting' : 'Studio online'}
          <small>{data.timezone}</small>
        </div>
      </aside>
      <main>
        <header>
          <div>
            <span className="eyebrow">
              WORKSPACE <ChevronRight />
              {page === 'Create a short' ? 'EDITOR' : page.toUpperCase()}
            </span>
            <h1>{editing && page === 'Create a short' ? 'Render again' : page}</h1>
          </div>
          {page === 'Create a short' ? (
            <span className="format">
              <GalleryVerticalEnd />
              9:16 &nbsp;·&nbsp; 1080p
            </span>
          ) : (
            <button className="primary" onClick={() => navigate('Create a short')}>
              <Plus />
              Create short
            </button>
          )}
        </header>
        {page === 'Create a short' && (
          <form className="editor" onSubmit={submit}>
            <section className="panel editorform">
              <div className="sectionHeading">
                <h2>
                  <FileText />
                  Your story
                </h2>
                {editing ? (
                  <button
                    type="button"
                    onClick={() => {
                      edit(null)
                      setCustom(null)
                    }}
                  >
                    Back to draft
                  </button>
                ) : (
                  <div className="switch">
                    {[
                      ['text', FileText, 'Paste text'],
                      ['batch', Layers, 'Batch'],
                      ...(data.reddit ? [['url', Link2, 'Reddit URL']] : []),
                    ].map(([k, Icon, title]) => (
                      <button
                        key={k}
                        type="button"
                        className={draft.mode === k ? 'selected' : ''}
                        onClick={() => setDraft({ ...draft, mode: k })}
                      >
                        <Icon />
                        {title}
                      </button>
                    ))}
                  </div>
                )}
              </div>
              {editing ? (
                <div className="draft">
                  <strong>{editing.title}</strong>
                  <p>{editing.content}</p>
                </div>
              ) : draft.mode !== 'url' ? (
                <div className="story">
                  <textarea
                    required
                    aria-label="Story"
                    value={draft.text}
                    maxLength={batch ? 250000 : 50000}
                    onChange={(e) => setDraft({ ...draft, text: e.target.value })}
                    placeholder={
                      batch
                        ? 'First title\nFirst story…\n---\nSecond title\nSecond story…'
                        : 'Paste a title on the first line and the story below it.\n\nYou can also paste a full Reddit post, including the heading and vote buttons.'
                    }
                  />
                  <footer>
                    {batch && <span>{batchStories.length}/25 stories · Separate with --- on its own line</span>}
                    <span>{draft.text.trim().split(/\s+/).filter(Boolean).length} words</span>
                    <span>
                      <Clock3 /> ~{Math.ceil(draft.text.trim().split(/\s+/).filter(Boolean).length / 2.5)}
                      s
                    </span>
                  </footer>
                </div>
              ) : (
                <>
                  <input
                    aria-label="Reddit URL"
                    type="url"
                    required
                    placeholder="https://www.reddit.com/r/…/comments/…"
                    value={draft.url}
                    onChange={(e) => setDraft({ ...draft, url: e.target.value })}
                  />
                  <p>
                    {data.reddit
                      ? 'Text posts of at least 45 seconds are eligible.'
                      : 'Reddit API disconnected. Configure your token in the server environment or use Paste text.'}
                  </p>
                </>
              )}
              <Options {...{ data, config, setCustom, run }} />
              <div className="submit">
                <NarrationNotice key={JSON.stringify([editing?.id, narrator?.id])}
                  storyId={editing?.id} narrator={narrator} />
                <button
                  className="primary"
                  disabled={
                    busy ||
                    narrator?.available === false ||
                    (batch && (!batchStories.length || batchStories.length > 25)) ||
                    (!editing && draft.mode === 'url' && !data.reddit)
                  }
                >
                  <Sparkles />
                  {busy ? 'Working…' : batch ? 'Queue batch' : 'Generate short'}
                </button>
              </div>
            </section>
            <Preview config={config} data={data} text={editing?.title || draft.text} />
          </form>
        )}
        {page === 'Dashboard' && (
          <>
            <div className="metrics">
              {[
                ['Videos', videos.length, 'Library'],
                ['In progress', pending, 'Queue'],
                [
                  'Failed',
                  stories.filter((s) => s.assetStatus === 'FAILED').length +
                    queue.filter((q) => q.status === 2).length,
                  'Queue',
                ],
                ['Submitted', publications.filter((p) => p.status === 'SUBMITTED').length, 'Publishing'],
              ].map(([k, n, p]) => (
                <button className="panel" key={k} onClick={() => navigate(p)}>
                  {k}
                  <ArrowUpRight />
                  <strong>{n}</strong>
                </button>
              ))}
            </div>
            <section className="panel">
              <h2>Recent activity</h2>
              {rows(stories.slice(0, 6))}
            </section>
          </>
        )}
        {page === 'Queue' && (
          <>
            <section className="panel">
              <h2>Render jobs</h2>
              {rows(stories)}
            </section>
            {data.reddit && (
              <section className="panel">
                <h2>Reddit imports</h2>
                {!queue.length && <p>No URLs in the queue.</p>}
                {queue.map((q) => (
                  <div className="row" key={q.id}>
                    <div className="grow">
                      {q.url}
                      <small>
                        {q.errorMessage} · {q.attempts} attempts
                      </small>
                    </div>
                    <span>{['Pending', 'Processed', 'Failed', 'Skipped', 'Cancelled'][q.status]}</span>
                    <button
                      onClick={() => action('queue/' + q.id + (q.status === 0 ? '/cancel' : '/retry'))}
                    >
                      {q.status === 0 ? 'Cancel' : 'Retry'}
                    </button>
                  </div>
                ))}
              </section>
            )}
          </>
        )}
        {page === 'Library' &&
          (videos.length ? (
            <div className="library">
              {videos.map((s) => (
                <section key={s.id} className="panel">
                  <button className="thumb" onClick={() => view(s)}>
                    <video muted preload="metadata" src={videoUrl(s.id) + '#t=0.3'} />
                    <Play fill="white" />
                  </button>
                  <h3>{s.title}</h3>
                  <small>{s.ttsVoice ? voiceName(data, s.ttsVoice) : 'Narrated'}</small>
                  <div className="buttons">
                    <button onClick={() => view(s)}>
                      {Object.values(data.platforms).some(Boolean) ? 'Review & publish' : 'Open'} <ChevronRight />
                    </button>
                    <button title="Render again" disabled={!!active(s)} onClick={() => rerender(s)}>
                      <RotateCw />
                    </button>
                    <button title="Delete" disabled={!!active(s)} onClick={() => remove(s)}>
                      <Trash2 />
                    </button>
                  </div>
                </section>
              ))}
            </div>
          ) : (
            <section className="panel">
              <Empty create={() => navigate('Create a short')} />
            </section>
          ))}
        {page === 'Publishing' && (
          <div className="publishing-layout">
            <Connections {...{ data, run, busy }} />
            <Calendar {...{ data, action, view }} />
          </div>
        )}
        {page === 'Settings' && <Settings data={data} run={run} busy={busy} />}
      </main>
      {watch && (
        <Viewer
          key={watch.id}
          story={watch}
          close={() => view(null)}
          data={data}
          busy={busy}
          run={run}
          navigate={navigate}
        />
      )}
      {(error || notice || offline) && (
        <button
          role="alert"
          className={'toast ' + (error || offline ? 'danger' : '')}
          onClick={() => {
            fail('')
            notify('')
          }}
        >
          {error || (offline ? 'Connection lost. Retrying…' : notice)}
          <X />
        </button>
      )}
    </div>
  )
}

function Empty({ create }) {
  return (
    <div className="empty">
      <MonitorPlay />
      <h3>No shorts here yet</h3>
      <button onClick={create}>
        Create your first short <ChevronRight />
      </button>
    </div>
  )
}

function NarrationNotice({ storyId, narrator }) {
  const [cache, setCache] = useState(null)
  const voice = narrator?.available && narrator.id
  useEffect(() => {
    if (!storyId || !voice) return
    let active = true
    api('stories/' + storyId + '/narration?voice=' + encodeURIComponent(voice))
      .then((result) => { if (active) setCache(result) })
      .catch(() => { if (active) setCache({ unknown: true }) })
    return () => { active = false }
  }, [storyId, voice])

  if (storyId && voice && !cache) return <small>Checking saved narration…</small>
  if (cache?.audio) return (
    <small role="status">
      {cache.captions ? 'Reusing narration and captions.' : 'Reusing narration. Captions will sync to the saved audio.'}
      {narrator.paid && ' No new speech credits.'}
    </small>
  )
  if (cache?.unknown) return <small>Could not verify saved audio. Generating narration may use credits.</small>
  if (narrator?.paid) return <small>ElevenLabs will receive the script and use credits for new narration.</small>
  return <small>Edge TTS receives your narration text.</small>
}

function Options({ data, config: c, setCustom, run }) {
  const set = (key, value) => setCustom({ ...c, [key]: value })
  const source = data.attributions?.[c.background]
  return (
    <>
      <Narrator data={data} value={c.voice} onChange={(v) => set('voice', v)} />
      <div className="sectionHeading">
        <h2>
          <Film />
          Background
        </h2>
        <label className="upload">
          <Upload />
          Upload
          <input
            type="file"
            accept=".mov,.mp4,.webm"
            onChange={(e) => {
              const f = e.target.files[0]
              if (!f) return
              const form = new FormData()
              form.append('file', f)
              run(
                async () => set('background', (await api('backgrounds', 'POST', form)).name),
                'Background added',
              )
              e.target.value = ''
            }}
          />
        </label>
      </div>
      <div className="scenes">
        {data.backgrounds.map((n) => (
          <button
            type="button"
            className={c.background === n ? 'current' : ''}
            key={n}
            onClick={() => set('background', n)}
            title={label(n)}
          >
            <video muted playsInline preload="metadata" src={bgSrc(n) + '#t=0.1'} />
            <span>{label(n)}</span>
            {c.background === n && <Check />}
          </button>
        ))}
      </div>
      {source && (
        <div className="credit">
          <strong>Automatic gameplay credit</strong>
          <small>{source.credit}</small>
          {source.review && <small className="review">{source.review}</small>}
        </div>
      )}
      <div className="line">
        <label>
          <input
            type="checkbox"
            checked={!c.background}
            onChange={(e) => set('background', e.target.checked ? '' : data.backgrounds[0] || '')}
          />
          Random background
        </label>
        <label>
          <input type="checkbox" checked={c.crop} onChange={(e) => set('crop', e.target.checked)} />
          Crop to fill
        </label>
      </div>
      <details>
        <summary>
          <SlidersHorizontal />
          Caption style <ChevronRight />
        </summary>
        <div className="fields">
          <label>
            Size · {c.fontSize}
            <input
              type="range"
              min="12"
              max="48"
              value={c.fontSize}
              onChange={(e) => set('fontSize', +e.target.value)}
            />
          </label>
          <label>
            Bottom margin · {c.margin}
            <input
              type="range"
              min="10"
              max="200"
              value={c.margin}
              onChange={(e) => set('margin', +e.target.value)}
            />
          </label>
        </div>
        <select aria-label="Caption color" value={c.color} onChange={(e) => set('color', e.target.value)}>
          {['white', 'gold', 'mint'].map((v) => (
            <option key={v} value={v}>
              {nice(v)}
            </option>
          ))}
        </select>
      </details>
    </>
  )
}

function Preview({ config: c, data, text }) {
  const video = useRef(),
    [playing, play] = useState(false)
  const name = c.background || data.backgrounds.find((file) => !data.attributions?.[file]?.review)
  return (
    <section className="panel preview">
      <div className="sectionHeading">
        <h2>
          <MonitorPlay />
          Preview
        </h2>
        <small>9:16</small>
      </div>
      <div className="phone">
        {name && (
          <video
            ref={video}
            muted
            playsInline
            loop
            src={bgSrc(name) + '#t=0.2'}
            style={{ objectFit: c.crop ? 'cover' : 'contain' }}
            onPlay={() => play(true)}
            onPause={() => play(false)}
          />
        )}
        <strong
          style={{
            bottom: c.margin / 2.88 + '%',
            fontSize: c.fontSize / 2.88 + 'cqw',
            color: { white: 'white', gold: '#ffda50', mint: '#80ffbd' }[c.color],
          }}
        >
          {text.trim().split(/\s+/).slice(0, 5).join(' ').slice(0, 65) || 'Your story starts here'}
        </strong>
        {name && (
          <button
            type="button"
            aria-label={playing ? 'Pause' : 'Play'}
            onClick={() => (playing ? video.current.pause() : video.current.play())}
          >
            {playing ? <Pause /> : <Play fill="white" />}
          </button>
        )}
      </div>
      <small>
        {name ? (c.background ? '' : 'Random example · ') + label(name) : 'Upload a background to begin'}
      </small>
      <small>Caption placement is approximate</small>
    </section>
  )
}

function Settings({ data, run, busy }) {
  const [s, set] = useState(data.settings)
  return (
    <>
      <ElevenLabs accounts={data.accounts} busy={busy} run={run} />
      <form
        className="panel settings"
        onSubmit={(e) => {
          e.preventDefault()
          run(() => api('settings', 'PUT', s), 'Defaults saved')
        }}
      >
        {data.reddit && (
          <>
            <h2>Automation</h2>
            <label>
              <input
                type="checkbox"
                checked={s.automation}
                onChange={(e) => set({ ...s, automation: e.target.checked })}
              />
              Process scheduled imports and renders
            </label>
            <p>Server time uses {data.timezone}. Manual jobs and approved publications run independently.</p>
            <div className="fields">
              {[
                ['startHour', 'Start hour', 0, 23],
                ['endHour', 'End hour', 1, 24],
                ['intervalMinutes', 'Interval in minutes', 1, 1440],
                ['dailyImports', 'Daily import limit', 1, 100],
              ].map(([k, title, min, max]) => (
                <label key={k}>
                  {title}
                  <input
                    type="number"
                    min={min}
                    max={max}
                    required
                    value={s[k]}
                    onChange={(e) => set({ ...s, [k]: e.target.value === '' ? '' : +e.target.value })}
                  />
                </label>
              ))}
            </div>
            <label>
              Subreddits for discovery
              <input
                placeholder="Separate names with commas, omit r/"
                value={s.communities}
                onChange={(e) => set({ ...s, communities: e.target.value })}
              />
            </label>
            <small>Leave blank to disable discovery. Requires approved Reddit API access.</small>
          </>
        )}
        <h2>Render defaults</h2>
        <Options data={data} config={s} setCustom={set} run={run} />
        {selectedVoice(data, s.voice)?.paid && (
          <small>Saving this default uses ElevenLabs for future stories, including scheduled renders.</small>
        )}
        <button className="primary" disabled={busy || selectedVoice(data, s.voice)?.available === false}>
          Save settings
        </button>
        <h2>Storage</h2>
        <small>
          Remove unused render folders older than 24 hours. Current videos and background clips are
          preserved.
        </small>
        <button
          type="button"
          disabled={busy}
          onClick={() => {
            if (confirm('Permanently remove unused render versions older than 24 hours?'))
              run(async () => {
                const n = await api('cleanup', 'POST')
                alert(n + ' unused render folders removed.')
              })
          }}
        >
          Clean old renders
        </button>
      </form>
    </>
  )
}

function Viewer({ story: s, close, data, run, navigate, busy }) {
  const [duration, length] = useState()
  useEffect(() => {
    const esc = (e) => {
      if (e.key === 'Escape') close()
    }
    window.addEventListener('keydown', esc)
    return () => window.removeEventListener('keydown', esc)
  }, [])
  return (
    <div className="shade">
      <section role="dialog" aria-label="Video review" className="panel viewer">
        <video
          controls
          playsInline
          src={videoUrl(s.id)}
          onLoadedMetadata={(e) => length(e.target.duration)}
        />
        <div>
          <div className="sectionHeading">
            <h2>{s.title}</h2>
            <button aria-label="Close" onClick={close}>
              <X />
            </button>
          </div>
          <div className="buttons">
            <a className="primary" href={videoUrl(s.id) + '?download=true'} download>
              <Download />
              Download
            </a>
          </div>
          {s.assetStatus === 'COMPLETE' ? (
            <Publish {...{ duration, data, run, navigate, busy }} story={s} />
          ) : (
            <p>Last successful version. Finish rendering to publish.</p>
          )}
        </div>
      </section>
    </div>
  )
}
