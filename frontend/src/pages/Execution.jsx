import { useState } from 'react'
import { Link, useParams } from 'react-router-dom'
import { getAnalysis } from '../services/api'
import { Empty, Heading, Load, Panel, Stats, Status, useAsync } from '../components/ui'

export default function Execution() {
  const { id } = useParams()
  const state = useAsync(() => getAnalysis(id), [id])
  const [filter, setFilter] = useState('All')
  return (
    <Load state={state}>{(r) => {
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
              <span className="bg-ok" style={{ width: `${(r.totals.passed / total) * 100}%` }} />
              <span className="bg-hot" style={{ width: `${(r.totals.failed / total) * 100}%` }} />
              <span className="bg-white/25" style={{ width: `${(r.totals.skipped / total) * 100}%` }} />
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
