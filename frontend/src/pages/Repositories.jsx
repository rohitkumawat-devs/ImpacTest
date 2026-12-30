import { useState } from 'react'
import { Link } from 'react-router-dom'
import { addRepository, getRepositories } from '../services/api'
import { Empty, Heading, Load, Status, useAsync, when } from '../components/ui'

export default function Repositories() {
  const state = useAsync(getRepositories)
  const [open, setOpen] = useState(false)
  const [url, setUrl] = useState('')
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)

  const submit = async (e) => {
    e.preventDefault()
    const trimmed = url.trim()
    if (!/^https:\/\/github\.com\/[\w.-]+\/[\w.-]+\/?$/.test(trimmed)) return setError('Enter a URL like https://github.com/owner/repository')
    setBusy(true)
    try { await addRepository(trimmed); setOpen(false); setUrl(''); setError(''); state.reload() }
    catch (err) { setError(err.message) }
    finally { setBusy(false) }
  }

  return (
    <>
      <Heading title="Repositories" text="Git repositories connected to ImpacTest.">
        <button className="btn" onClick={() => setOpen(!open)}>{open ? 'Cancel' : 'Connect repository'}</button>
      </Heading>
      {open && (
        <form onSubmit={submit} className="card mb-4 p-4">
          <label className="text-xs text-mute" htmlFor="url">GitHub URL</label>
          <div className="mt-1.5 flex flex-wrap gap-2">
            <input id="url" autoFocus className="input !flex-1" value={url} onChange={(e) => setUrl(e.target.value)} disabled={busy} placeholder="https://github.com/owner/repository" />
            <button className="btn" disabled={busy}>{busy ? 'Connecting…' : 'Connect'}</button>
          </div>
          {error && <p className="mt-2 text-sm text-hot" role="alert">{error}</p>}
        </form>
      )}
      <Load state={state}>{(repos) => !repos.length ? <Empty title="No repositories" text="Connect a Git repository to begin." /> : (
        <div className="grid gap-4 md:grid-cols-2 xl:grid-cols-3">
          {repos.map((r) => (
            <article key={r.id} className="card flex flex-col p-5 transition-colors hover:border-white/30">
              <div className="flex items-start justify-between gap-2"><h2 className="font-semibold">{r.name}</h2><Status value={r.status} /></div>
              <a className="mt-1 truncate text-xs text-mute hover:text-white" href={r.url} target="_blank" rel="noreferrer">{r.url}</a>
              <dl className="my-5 grid grid-cols-3 gap-2 text-xs">
                {[['Language', r.language], ['Branch', r.branch], ['Last analyzed', r.lastAnalyzed ? when(r.lastAnalyzed) : '—']].map(([k, v]) => <div key={k}><dt className="text-mute">{k}</dt><dd className="mt-1">{v}</dd></div>)}
              </dl>
              <div className="mt-auto flex gap-2">
                <Link to={`/new-analysis?repo=${r.id}`} className="btn">Analyze</Link>
                <Link to={`/history?q=${encodeURIComponent(r.name)}`} className="btn btn-ghost">History</Link>
              </div>
            </article>
          ))}
        </div>
      )}</Load>
    </>
  )
}
