import React, { useState } from 'react'
import { api } from './api'

export default function ElevenLabs({ accounts, busy, run }) {
  const [usage, setUsage] = useState(null)
  const { saved, server } = accounts.elevenLabs
  const local = accounts.local && location.hostname === '127.0.0.1'

  function save(event) {
    event.preventDefault()
    const input = event.currentTarget.elements.apiKey
    const key = input.value.trim()
    input.value = ''
    setUsage(null)
    run(() => api('accounts/elevenlabs', 'PUT', { key }), 'Key saved. Choose a narrator under Render defaults.')
  }

  function checkPlan() {
    setUsage(null)
    run(async () => setUsage(await api('accounts/elevenlabs/usage', 'POST')))
  }

  function remove() {
    if (!confirm('Remove the local key? Pending ElevenLabs renders will need a key to finish.')) return
    setUsage(null)
    run(() => api('accounts/elevenlabs', 'DELETE'), 'Local key removed')
  }

  return (
    <section className="panel settings" aria-label="ElevenLabs">
      <h2>ElevenLabs</h2>
      {saved || server ? (
        <>
          <p>{server ? 'Key configured on the server' : 'Key saved locally'} · Multilingual v2</p>
          <div className="fields">
            <button type="button" disabled={busy} onClick={checkPlan}>Check plan and usage</button>
            {local && saved && (
              <button type="button" disabled={busy} onClick={remove}>Remove local key</button>
            )}
          </div>
          {usage && (
            <p role="status">
              <strong>{usage.tier}</strong> · {usage.used.toLocaleString()} of {usage.limit.toLocaleString()} credits used
            </p>
          )}
          <small>Checking the plan requires User read access and generates no speech. Choose a narrator below to use ElevenLabs.</small>
        </>
      ) : local ? (
        <form onSubmit={save} className="speech-key">
          <small>
            <a href="https://elevenlabs.io/app/developers/api-keys" target="_blank" rel="noreferrer">Create an API key</a>
            {' '}on your Starter account with Text to Speech access. User read access is optional for checking usage.
          </small>
          <label>
            ElevenLabs API key
            <input type="password" name="apiKey" autoComplete="new-password" placeholder="Paste key here"
              required minLength={16} maxLength={512} disabled={busy} />
          </label>
          <button className="primary" disabled={busy}>Save key</button>
          <small>Stored in a private, owner-only file on this computer. Saving a key does not use credits or change your default voice.</small>
        </form>
      ) : (
        <small>Open Studio at 127.0.0.1 to save a key locally or set ELEVENLABS_API_KEY on the server and restart.</small>
      )}
    </section>
  )
}
