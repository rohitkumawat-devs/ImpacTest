import { useCallback, useEffect, useRef, useState } from 'react'
import { Link, useNavigate, useOutletContext, useSearchParams } from 'react-router-dom'
import { ANALYSIS_POLL_INTERVAL_MS, getRepositories, pollAnalysisStatus, startAnalysis } from '../services/api'
import { useAuth } from '../context/AuthContext'
import { readSettings } from '../services/settings'
import { Heading, Load, Panel, useAsync } from '../components/ui'

const LIVE_MODE = Boolean(import.meta.env.VITE_API_URL)

function getSteps(analysis) {
  const status = analysis?.backendStatus ?? analysis?.status
  const reachedRunning = status === 'RUNNING' || status === 'COMPLETED' || Boolean(analysis?.startedAt)
  return [
    {
      label: 'Queued (PENDING)',
      done: status === 'RUNNING' || status === 'COMPLETED' || (status === 'FAILED' && reachedRunning),
      active: status === 'PENDING',
      failed: status === 'FAILED' && !reachedRunning,
    },
    {
      label: 'Running (RUNNING)',
      done: status === 'COMPLETED',
      active: status === 'RUNNING',
      failed: status === 'FAILED' && reachedRunning,
    },
    {
      label: status === 'FAILED' ? 'Failed (FAILED)' : 'Completed (COMPLETED)',
      done: status === 'COMPLETED',
      active: false,
      failed: status === 'FAILED',
    },
  ]
}

export default function NewAnalysis() {
  const state = useAsync(getRepositories)
  const [params] = useSearchParams()
  const { repo } = useOutletContext()
  const go = useNavigate()
  const { checkSession } = useAuth()
  const [repoId, setRepoId] = useState(params.get('repo') || (repo === 'all' ? '' : repo))
  const [edited, setBase] = useState(null)
  // until the user types, the base follows the selected repository's default branch
  const selectedRepo = state.data?.find((r) => r.id === repoId)
  const base = edited ?? selectedRepo?.branch ?? readSettings().defaultBranch
  const [target, setTarget] = useState('')
  const [submitting, setSubmitting] = useState(false)
  const [analysis, setAnalysis] = useState(null)
  const [error, setError] = useState('')
  const [pollError, setPollError] = useState('')
  const [pollStopped, setPollStopped] = useState(false)

  const inFlightSubmit = useRef(false)
  const cancelPollRef = useRef(null)
  const mountedRef = useRef(true)

  const stopPolling = useCallback(() => {
    if (cancelPollRef.current) {
      cancelPollRef.current()
      cancelPollRef.current = null
    }
  }, [])

  useEffect(() => {
    mountedRef.current = true
    return () => {
      mountedRef.current = false
      stopPolling()
    }
  }, [stopPolling])

  const beginPolling = useCallback((analysisId, immediate = false) => {
    stopPolling()
    setPollError('')
    setPollStopped(false)

    cancelPollRef.current = pollAnalysisStatus(analysisId, {
      intervalMs: ANALYSIS_POLL_INTERVAL_MS,
      immediate,
      onUpdate: (latest) => {
        if (!mountedRef.current) return
        setPollError('')
        setAnalysis(latest)
      },
      onComplete: (latest) => {
        cancelPollRef.current = null
        if (!mountedRef.current) return
        inFlightSubmit.current = false
        setSubmitting(false)
        go(`/analyses/${latest.id}`)
      },
      onFailed: (latest) => {
        cancelPollRef.current = null
        if (!mountedRef.current) return
        inFlightSubmit.current = false
        setSubmitting(false)
        setError(latest?.errorMessage || 'Analysis failed.')
      },
      onError: (err, { stopped }) => {
        if (!mountedRef.current) return
        setPollError(err.message || 'Unable to check analysis status.')
        if (stopped) {
          cancelPollRef.current = null
          setPollStopped(true)
        }
      },
    })
  }, [go, stopPolling])

  const status = analysis?.backendStatus ?? analysis?.status ?? null
  const inProgress = submitting || status === 'PENDING' || status === 'RUNNING'
  const locked = inProgress || pollStopped
  const trimmedBase = base.trim()
  const trimmedTarget = target.trim()
  const invalidRepoSelection = Boolean(repoId && state.data && !selectedRepo)
  const ready = Boolean(selectedRepo && trimmedBase && trimmedTarget && trimmedBase !== trimmedTarget)

  const start = async (e) => {
    e.preventDefault()
    if (inFlightSubmit.current || locked) return
    // if the session is gone, this signs out and the route guard sends the user to login
    if (!checkSession()) return
    if (!ready) return

    inFlightSubmit.current = true
    setSubmitting(true)
    setError('')
    setPollError('')
    setPollStopped(false)
    setAnalysis(null)

    try {
      const created = await startAnalysis({ repoId, base: trimmedBase, target: trimmedTarget })
      if (!mountedRef.current) return

      setAnalysis(created)

      if (!LIVE_MODE || created.status === 'COMPLETED') {
        inFlightSubmit.current = false
        setSubmitting(false)
        go(`/analyses/${created.id}`)
        return
      }
      if (created.status === 'FAILED') {
        inFlightSubmit.current = false
        setSubmitting(false)
        setError(created.errorMessage || 'Analysis failed.')
        return
      }
      if (created.status === 'PENDING' || created.status === 'RUNNING') {
        setSubmitting(false)
        beginPolling(created.id, false)
        return
      }

      inFlightSubmit.current = false
      setSubmitting(false)
      setError(`Unexpected analysis status: ${created.status ?? 'unknown'}.`)
    } catch (err) {
      if (!mountedRef.current) return
      inFlightSubmit.current = false
      setSubmitting(false)
      setError(err.message)
    }
  }

  const retryStatusCheck = () => {
    if (analysis?.id == null) return
    beginPolling(analysis.id, true)
  }

  const resetForm = () => {
    stopPolling()
    inFlightSubmit.current = false
    setSubmitting(false)
    setAnalysis(null)
    setError('')
    setPollError('')
    setPollStopped(false)
  }

  const steps = getSteps(analysis)
  const statusLabel = status ?? (submitting ? 'Submitting…' : 'Idle')

  return (
    <>
      <Heading title="New Analysis" text="Compare two points in history and run only the affected tests." />
      <div className="grid gap-4 lg:grid-cols-2">
        <Load state={state}>{(repos) => (
          <form onSubmit={start} className="card space-y-5 p-5">
            <label className="block text-sm font-medium">1. Repository
              <select className="input mt-2" value={repoId} disabled={locked} onChange={(e) => { setRepoId(e.target.value); setBase(null) }}>
                <option value="">Select a repository</option>
                {repos.map((r) => <option key={r.id} value={r.id}>{r.name}</option>)}
              </select>
            </label>
            <label className="block text-sm font-medium">2. Base branch or commit
              <input className="input mt-2 font-mono" value={base} disabled={locked} onChange={(e) => setBase(e.target.value)} />
            </label>
            <label className="block text-sm font-medium">3. Target branch or commit
              <input className="input mt-2 font-mono" value={target} disabled={locked} onChange={(e) => setTarget(e.target.value)} placeholder="feature/discounts" />
            </label>
            {invalidRepoSelection && <p className="text-sm text-warn">Selected repository was not found. Choose a repository from the list.</p>}
            {base && trimmedBase === trimmedTarget && <p className="text-sm text-warn">Base and target must be different.</p>}
            {error && <p className="text-sm text-hot" role="alert">{error}</p>}
            {pollError && (
              <p className="text-sm text-warn" role="alert">
                {pollStopped ? pollError : `${pollError} Retrying…`}
              </p>
            )}
            <button className="btn w-full" disabled={!ready || locked}>{inProgress ? 'Analyzing…' : '4. Start impact analysis'}</button>
          </form>
        )}</Load>
        <Panel title="Progress" action={<span className="text-xs text-mute">{analysis?.id != null ? `#${analysis.id} · ${statusLabel}` : statusLabel}</span>}>
          <ol className="p-5">
            {steps.map((s, i) => (
              <li key={s.label} className="relative flex gap-3 pb-5 last:pb-0">
                {i < steps.length - 1 && <span className={`absolute left-[5px] top-4 h-full w-px ${s.done ? 'bg-white/60' : 'bg-line'}`} />}
                <span className={`relative mt-1 h-[11px] w-[11px] rounded-full border ${s.done ? 'border-white bg-white' : s.failed ? 'border-hot bg-hot' : s.active ? 'animate-pulse border-hot bg-hot' : 'border-white/25 bg-panel'}`} />
                <span className={`text-sm ${s.done || s.active || s.failed ? 'text-white' : 'text-mute'}`}>{s.label}</span>
              </li>
            ))}
          </ol>
          {(status === 'FAILED' || pollStopped) && (
            <div className="flex flex-wrap gap-2 border-t border-line px-5 py-4">
              {pollStopped && <button type="button" className="btn" onClick={retryStatusCheck}>Retry status check</button>}
              {status === 'FAILED' && <button type="button" className="btn" onClick={resetForm}>Try again</button>}
              {pollStopped && <button type="button" className="btn btn-ghost" onClick={resetForm}>Start over</button>}
              <Link to="/repositories" className="btn btn-ghost">Back to repositories</Link>
            </div>
          )}
        </Panel>
      </div>
    </>
  )
}
