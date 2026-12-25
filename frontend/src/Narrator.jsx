import React, { useEffect, useState } from 'react'
import { AudioLines, Play } from 'lucide-react'

export function selectedVoice(data, id) {
  return data.narrators.find((v) => v.id === (id || data.defaultVoice))
}

export function voiceName(data, id) {
  return selectedVoice(data, id)?.name || (id && id !== 'random' ? id : 'Random narrator')
}

export function rerenderVoice(data, story) {
  // A failed replacement can have a different requested voice from the previous video.
  const requested = story.requestedVoice
  const actual = story.ttsVoice
  if (actual && (story.assetStatus === 'COMPLETE' || !requested || requested === 'random')
      && data.narrators.some((v) => v.id === actual)) return actual
  return requested ?? data.settings.voice
}

function Sample({ voice }) {
  const [url, setUrl] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const request = React.useRef()
  useEffect(() => () => request.current?.abort(), [])
  useEffect(() => () => {
    if (url) URL.revokeObjectURL(url)
  }, [url])

  async function preview() {
    const controller = new AbortController()
    request.current = controller
    setBusy(true)
    setError('')
    try {
      const response = await fetch('/api/voices/preview?voice=' + encodeURIComponent(voice.id), {
        method: 'POST',
        headers: { 'X-AutoShorts': '1' },
        signal: controller.signal,
      })
      if (!response.ok) {
        const detail = await response.json().catch(() => null)
        throw new Error(detail?.message || 'Could not load the voice preview.')
      }
      const audio = await response.blob()
      if (!controller.signal.aborted) setUrl(URL.createObjectURL(audio))
    } catch (e) {
      if (!controller.signal.aborted) setError(e.message)
    } finally {
      if (!controller.signal.aborted) setBusy(false)
    }
  }

  return (
    <>
      {url ? (
        <audio controls autoPlay src={url} aria-label={voice.name + ' sample'} />
      ) : (
        <button type="button" disabled={busy} onClick={preview}>
          <Play /> {busy ? 'Loading…' : 'Preview'}
        </button>
      )}
      {error && <small role="alert">{error}</small>}
    </>
  )
}

export default function Narrator({ data, value, onChange }) {
  const selected = selectedVoice(data, value)
  const options = (paid) => data.narrators.filter((v) => v.paid === paid).map((v) => (
    <option key={v.id} value={v.id} disabled={!v.available}>
      {v.name} · {v.style}
    </option>
  ))
  const enabled = data.narrators.some((v) => v.paid && v.available)
  return (
    <div className="narrator">
      <label>
        <span><AudioLines /> Narrator</span>
        <select value={value} onChange={(e) => onChange(e.target.value)}>
          <option value="">Default · {voiceName(data, '')}</option>
          <option value="random">Random Edge narrator</option>
          <optgroup label="Edge · No API key">{options(false)}</optgroup>
          <optgroup label={enabled ? 'ElevenLabs · Uses credits' : 'ElevenLabs · API key required'}>
            {options(true)}
          </optgroup>
        </select>
      </label>
      {selected?.available && <Sample key={selected.id} voice={selected} />}
      {selected?.paid && selected.available && (
        <small>ElevenLabs uses credits for the first preview and new narration. Reusing the same story audio is free.</small>
      )}
      {!enabled && (
        <small>Add an ElevenLabs key in Settings to unlock Adam, Sawyer, Jade and Maisie.</small>
      )}
      {selected && !selected.available && <small role="alert">Choose an available voice to continue.</small>}
    </div>
  )
}
