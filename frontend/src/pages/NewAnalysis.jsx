import { useEffect, useState } from 'react'
import { useNavigate, useOutletContext, useSearchParams } from 'react-router-dom'
import { getRepositories, startAnalysis } from '../services/api'
import { useAuth } from '../context/AuthContext'
import { readSettings } from '../services/settings'
import { Heading, Load, Panel, useAsync } from '../components/ui'

const STAGES = ['Repository loading', 'Git change detection', 'Java source parsing', 'Dependency graph construction', 'Impact analysis', 'Test selection', 'Test execution']

export default function NewAnalysis() {
  const state = useAsync(getRepositories)
  const [params] = useSearchParams()
  const { repo } = useOutletContext()
  const go = useNavigate()
  const { checkSession } = useAuth()
  const [repoId, setRepoId] = useState(params.get('repo') || (repo === 'all' ? '' : repo))
  const [edited, setBase] = useState(null)
  // until the user types, the base follows the selected repository's default branch
  const base = edited ?? state.data?.find((r) => r.id === repoId)?.branch ?? readSettings().defaultBranch
  const [target, setTarget] = useState('')
  const [stage, setStage] = useState(-1)
  const [result, setResult] = useState(null)
  const [error, setError] = useState('')
  const running = stage >= 0

  useEffect(() => {
    if (!running || !result) return
    if (stage >= STAGES.length) { const id = setTimeout(() => go(`/analyses/${result.id}`), 500); return () => clearTimeout(id) }
    const id = setTimeout(() => setStage(stage + 1), 650)
    return () => clearTimeout(id)
  }, [stage, result, running, go])

  const start = async (e) => {
    e.preventDefault()
    // if the session is gone, this signs out and the route guard sends the user to login
    if (!checkSession()) return
    setError(''); setStage(0)
    try { setResult(await startAnalysis({ repoId, base: base.trim(), target: target.trim() })) }
    catch (err) { setError(err.message); setStage(-1) }
  }

  const ready = repoId && base.trim() && target.trim() && base.trim() !== target.trim()

  return (
    <>
      <Heading title="New Analysis" text="Compare two points in history and run only the affected tests." />
      <div className="grid gap-4 lg:grid-cols-2">
        <Load state={state}>{(repos) => (
          <form onSubmit={start} className="card space-y-5 p-5">
            <label className="block text-sm font-medium">1. Repository
              <select className="input mt-2" value={repoId} disabled={running} onChange={(e) => { setRepoId(e.target.value); setBase(null) }}>
                <option value="">Select a repository</option>
                {repos.map((r) => <option key={r.id} value={r.id}>{r.name}</option>)}
              </select>
            </label>
            <label className="block text-sm font-medium">2. Base branch or commit
              <input className="input mt-2 font-mono" value={base} disabled={running} onChange={(e) => setBase(e.target.value)} />
            </label>
            <label className="block text-sm font-medium">3. Target branch or commit
              <input className="input mt-2 font-mono" value={target} disabled={running} onChange={(e) => setTarget(e.target.value)} placeholder="feature/discounts" />
            </label>
            {base && base.trim() === target.trim() && <p className="text-sm text-warn">Base and target must be different.</p>}
            {error && <p className="text-sm text-hot" role="alert">{error}</p>}
            <button className="btn w-full" disabled={!ready || running}>{running ? 'Analyzing…' : '4. Start impact analysis'}</button>
          </form>
        )}</Load>
        <Panel title="Progress" action={<span className="text-xs text-mute">{Math.max(0, Math.min(stage, STAGES.length))} / {STAGES.length}</span>}>
          <ol className="p-5">
            {STAGES.map((s, i) => (
              <li key={s} className="relative flex gap-3 pb-5 last:pb-0">
                {i < STAGES.length - 1 && <span className={`absolute left-[5px] top-4 h-full w-px ${stage > i ? 'bg-white/60' : 'bg-line'}`} />}
                <span className={`relative mt-1 h-[11px] w-[11px] rounded-full border ${stage > i ? 'border-white bg-white' : stage === i ? 'animate-pulse border-hot bg-hot' : 'border-white/25 bg-panel'}`} />
                <span className={`text-sm ${stage >= i ? 'text-white' : 'text-mute'}`}>{s}</span>
              </li>
            ))}
          </ol>
        </Panel>
      </div>
    </>
  )
}
