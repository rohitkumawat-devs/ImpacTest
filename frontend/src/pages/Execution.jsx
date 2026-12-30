import { useState } from 'react'
import { Link, useParams } from 'react-router-dom'
import { getAnalysis } from '../services/api'
import { Empty, Heading, Load, Panel, Stats, Status, useAsync } from '../components/ui'

const show = (value) => (value == null ? '—' : value)

export default function Execution() {
  const { id } = useParams()
  const state = useAsync(() => getAnalysis(id), [id])
  const [filter, setFilter] = useState('All')
  return (
    <Load state={state}>{(r) => {
      if (r.isLive) {
        const isPendingOrRunning = r.backendStatus === 'PENDING' || r.backendStatus === 'RUNNING'
        const isFailed = r.backendStatus === 'FAILED'
        const results = r.executionResults ?? []
        const hasExecuted = r.testsExecuted && results.length > 0
        const total = r.totals?.totalTests ?? (
          r.totals?.selected != null && r.totals?.skipped != null
            ? r.totals.selected + r.totals.skipped
            : null
        )
        const pct = (value) => (total && value != null ? `${(value / total) * 100}%` : '0%')
        const shown = results.filter((c) => filter === 'All' || c.status === filter)

        return (
          <>
            <Heading title="Test execution" text={`${r.id} · ${r.repo} · ${r.base} → ${r.branch}`}>
              <Link to={`/analyses/${r.id}`} className="btn btn-ghost">← Back to report</Link>
            </Heading>

            {isPendingOrRunning && (
              <Empty
                title={`Analysis is ${r.backendStatus.toLowerCase()}`}
                text="Execution results will appear once the analysis completes."
              >
                <button className="btn" onClick={state.reload}>Refresh status</button>
              </Empty>
            )}

            {isFailed && (
              <Empty
                title="Analysis failed"
                text={r.errorMessage || 'Analysis failed before test execution completed.'}
              >
                <Link to={`/analyses/${r.id}`} className="btn btn-ghost">← Back to report</Link>
              </Empty>
            )}

            {!isPendingOrRunning && !isFailed && (
              <>
                <Stats items={[
                  ['Total tests', show(total)],
                  ['Passed', hasExecuted ? r.totals?.passed ?? '—' : '—', hasExecuted ? 'text-ok' : 'text-mute'],
                  ['Failed', hasExecuted ? r.totals?.failed ?? '—' : '—', hasExecuted && r.totals?.failed ? 'text-hot' : 'text-mute'],
                  ['Skipped', show(r.totals?.skipped), 'text-mute'],
                  ['Duration', hasExecuted && r.duration != null ? `${(r.duration / 1000).toFixed(2)}s` : '—'],
                  ['Executed', hasExecuted ? results.length : '—'],
                ]} />

                <div className="card mb-4 p-4">
                  <div className="flex h-2 overflow-hidden rounded-full bg-line">
                    <span className="bg-ok" style={{ width: hasExecuted ? pct(r.totals?.passed) : '0%' }} />
                    <span className="bg-hot" style={{ width: hasExecuted ? pct(r.totals?.failed) : '0%' }} />
                    <span className="bg-white/25" style={{ width: pct(r.totals?.skipped) }} />
                  </div>
                  <p className="mt-2 text-xs text-mute">
                    {hasExecuted
                      ? `Run complete: ${results.length} test class${results.length === 1 ? '' : 'es'} executed.`
                      : 'Tests were not executed for this analysis run.'}
                  </p>
                </div>

                {!hasExecuted ? (
                  <Empty
                    title="Tests were not executed"
                    text="Test execution is currently disabled by default on the backend (executeTests=false), or no impacted tests were executed for this run."
                  />
                ) : (
                  <Panel title="Execution results" action={
                    <div className="flex gap-1">{['All', 'Passed', 'Failed', 'Error', 'Skipped'].map((f) => <button key={f} onClick={() => setFilter(f)} className={`rounded-full px-3 py-1 text-xs ${filter === f ? 'bg-white text-ink' : 'text-mute hover:text-white'}`}>{f}</button>)}</div>
                  }>
                    {!shown.length && <Empty title={`No ${filter.toLowerCase()} tests`} text="Choose another filter." />}
                    {shown.map((c) => {
                      const row = (
                        <div className="flex flex-1 items-center justify-between gap-3 text-sm">
                          <span className="min-w-0 truncate font-mono">{c.testClass}</span>
                          <span className="flex items-center gap-4">
                            <span className="text-xs tabular-nums text-mute">{c.testsRun} run · {c.failures} fail · {c.errors} err</span>
                            <span className="text-xs tabular-nums text-mute">{c.executionTimeMs} ms</span>
                            <span className="w-16"><Status value={c.status} /></span>
                          </span>
                        </div>
                      )
                      return c.errorMessage ? (
                        <details key={c.testClass} open className="border-b border-line bg-hot/5 px-4 py-3 last:border-0">
                          <summary className="flex cursor-pointer items-center gap-2"><span className="text-hot">▾</span>{row}</summary>
                          <pre className="mt-2 overflow-x-auto rounded-lg border border-line bg-ink p-3 text-xs leading-5 text-mute">{c.errorMessage}</pre>
                        </details>
                      ) : <div key={c.testClass} className="flex border-b border-line px-4 py-3 last:border-0">{row}</div>
                    })}
                  </Panel>
                )}
              </>
            )}
          </>
        )
      }

      const all = [
        ...r.selected.flatMap((s) => s.cases.map((c) => ({ ...c, cls: s.test }))),
        ...r.skipped.map((s) => ({ cls: s.test, name: `${s.n} tests`, status: 'Skipped', count: s.n })),
      ]
      const shown = all.filter((c) => filter === 'All' || c.status === filter)
      const total = r.totals.selected + r.totals.skipped
      return (
        <>
          <Heading title="Test execution" text={`${r.id} · ${r.repo} · Maven, JUnit 5`}>
            <Link to={`/analyses/${r.id}`} className="btn btn-ghost">← Back to report</Link>
          </Heading>
          <Stats items={[['Total tests', total], ['Passed', r.totals.passed, 'text-ok'], ['Failed', r.totals.failed, r.totals.failed ? 'text-hot' : ''], ['Skipped', r.totals.skipped, 'text-mute'], ['Duration', `${(r.duration / 1000).toFixed(2)}s`], ['Executed', r.totals.selected]]} />
          <div className="card mb-4 p-4">
            <div className="flex h-2 overflow-hidden rounded-full bg-line">
              <span className="bg-ok" style={{ width: `${total ? (r.totals.passed / total) * 100 : 0}%` }} />
              <span className="bg-hot" style={{ width: `${total ? (r.totals.failed / total) * 100 : 0}%` }} />
              <span className="bg-white/25" style={{ width: `${total ? (r.totals.skipped / total) * 100 : 0}%` }} />
            </div>
            <p className="mt-2 text-xs text-mute">Run complete: {r.totals.selected} of {total} tests executed.</p>
          </div>
          <Panel title="Individual results" action={
            <div className="flex gap-1">{['All', 'Passed', 'Failed', 'Skipped'].map((f) => <button key={f} onClick={() => setFilter(f)} className={`rounded-full px-3 py-1 text-xs ${filter === f ? 'bg-white text-ink' : 'text-mute hover:text-white'}`}>{f}</button>)}</div>
          }>
            {!shown.length && <Empty title={`No ${filter.toLowerCase()} tests`} text="Choose another filter." />}
            {shown.map((c) => {
              const row = <div className="flex flex-1 items-center justify-between gap-3 text-sm"><span className="min-w-0 truncate font-mono"><span className="text-mute">{c.cls} › </span>{c.name}</span><span className="flex items-center gap-4">{c.ms && <span className="text-xs tabular-nums text-mute">{c.ms} ms</span>}<span className="w-16"><Status value={c.status} /></span></span></div>
              return c.trace ? (
                <details key={c.cls + c.name} open className="border-b border-line bg-hot/5 px-4 py-3 last:border-0">
                  <summary className="flex cursor-pointer items-center gap-2"><span className="text-hot">▾</span>{row}</summary>
                  <p className="mt-3 text-sm text-hot">{c.message}</p>
                  <pre className="mt-2 overflow-x-auto rounded-lg border border-line bg-ink p-3 text-xs leading-5 text-mute">{c.trace}</pre>
                </details>
              ) : <div key={c.cls + c.name} className="flex border-b border-line px-4 py-3 last:border-0">{row}</div>
            })}
          </Panel>
        </>
      )
    }}</Load>
  )
}
