import { Link, useOutletContext } from 'react-router-dom'
import { Area, AreaChart, CartesianGrid, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { getAnalyses, getRepositories } from '../services/api'
import { Empty, Heading, Load, Panel, Stats, Status, Table, useAsync, when } from '../components/ui'

function sumKnown(runs, selector) {
  let hasValue = false
  let total = 0
  for (const run of runs) {
    const value = selector(run)
    if (typeof value === 'number' && Number.isFinite(value)) {
      hasValue = true
      total += value
    }
  }
  return hasValue ? total : null
}

function repoSummary(repo, allAnalyses) {
  if (repo.runs != null) return { runs: repo.runs, lastAnalyzed: repo.lastAnalyzed, status: repo.status }
  const repoRuns = allAnalyses.filter((a) => String(a.repoId) === repo.id)
  if (!repoRuns.length) return { runs: 0, lastAnalyzed: null, status: repo.status }
  const sorted = [...repoRuns].sort((a, b) => new Date(b.date || 0) - new Date(a.date || 0))
  return {
    runs: repoRuns.length,
    lastAnalyzed: sorted[0].date ?? null,
    status: sorted[0].status,
  }
}

export default function Dashboard() {
  const { repo } = useOutletContext()
  const state = useAsync(() => Promise.all([getRepositories(), getAnalyses()]))
  return (
    <>
      <Heading title="Welcome to ImpacTest" text="What changed, what it affects, and what ran.">
        <Link to="/new-analysis" className="btn">New Analysis</Link>
      </Heading>
      <Load state={state}>{([repos, all]) => {
        const runs = all.filter((r) => repo === 'all' || String(r.repoId) === repo)
        const testsAnalyzed = sumKnown(runs, (r) => (
          r.totals?.selected != null && r.totals?.skipped != null
            ? r.totals.selected + r.totals.skipped
            : null
        ))
        const selectedTotal = sumKnown(runs, (r) => r.totals?.selected ?? null)
        const passedTotal = sumKnown(runs, (r) => r.totals?.passed ?? null)
        const failedTotal = sumKnown(runs, (r) => r.totals?.failed ?? null)
        const trend = [...runs]
          .reverse()
          .filter((r) => r.totals?.selected != null && r.totals?.skipped != null)
          .map((r) => ({ name: String(r.id), Selected: r.totals.selected, Total: r.totals.selected + r.totals.skipped }))
        return (
          <>
            <Stats items={[
              ['Repositories', repo === 'all' ? repos.length : 1],
              ['Analysis runs', runs.length],
              ['Tests analyzed', testsAnalyzed ?? '—'],
              ['Selected to run', selectedTotal ?? '—'],
              ['Passed', passedTotal ?? '—', passedTotal != null ? 'text-ok' : 'text-mute'],
              ['Failed', failedTotal ?? '—', failedTotal != null ? 'text-hot' : 'text-mute'],
            ]} />
            {!runs.length ? <Empty title="No analyses yet" text="Run your first analysis to see trends here."><Link to="/new-analysis" className="btn">New Analysis</Link></Empty> : (
              <div className="grid gap-4 xl:grid-cols-3">
                <Panel title="Test execution trend" className="xl:col-span-2" action={<span className="text-xs text-mute">White: selected · Grey: total</span>}>
                  {trend.length ? (
                    <div className="h-64 p-3">
                      <ResponsiveContainer>
                        <AreaChart data={trend} margin={{ left: -24, right: 8, top: 8 }}>
                          <CartesianGrid stroke="#222224" vertical={false} />
                          <XAxis dataKey="name" stroke="#99999e" fontSize={11} tickLine={false} />
                          <YAxis stroke="#99999e" fontSize={11} tickLine={false} axisLine={false} />
                          <Tooltip contentStyle={{ background: '#101011', border: '1px solid #222224', borderRadius: 8, fontSize: 12 }} />
                          <Area dataKey="Total" stroke="#66666c" fill="#66666c" fillOpacity={0.08} />
                          <Area dataKey="Selected" stroke="#fff" fill="#fff" fillOpacity={0.12} />
                        </AreaChart>
                      </ResponsiveContainer>
                    </div>
                  ) : (
                    <div className="flex h-64 items-center justify-center p-4 text-sm text-mute">
                      No completed analysis summaries yet.
                    </div>
                  )}
                </Panel>
                <Panel title="Repository status" action={<Link to="/repositories" className="text-xs text-mute hover:text-white">View all →</Link>}>
                  {repos.filter((r) => repo === 'all' || r.id === repo).map((r) => {
                    const meta = repoSummary(r, all)
                    return (
                      <div key={r.id} className="flex items-center justify-between border-b border-line px-4 py-3 last:border-0">
                        <div><p className="text-sm">{r.name}</p><p className="text-xs text-mute">{meta.runs} runs · {meta.lastAnalyzed ? when(meta.lastAnalyzed) : '—'}</p></div>
                        <Status value={meta.status} />
                      </div>
                    )
                  })}
                </Panel>
                <Panel title="Recent analyses" className="xl:col-span-3">
                  <Table head={['ID', 'Repository', 'Branch', 'Selected', 'Result', 'When', '']}>
                    {runs.slice(0, 5).map((r) => (
                      <tr key={r.id} className="hover:bg-white/3">
                        <td className="font-mono">{r.id}</td>
                        <td>{r.repo}</td>
                        <td className="text-mute">{r.branch}</td>
                        <td>{r.totals?.selected != null && r.totals?.skipped != null ? `${r.totals.selected} of ${r.totals.selected + r.totals.skipped}` : '—'}</td>
                        <td><Status value={r.status} /></td>
                        <td className="text-mute">{r.date ? when(r.date) : '—'}</td>
                        <td><Link to={`/analyses/${r.id}`}>View report →</Link></td>
                      </tr>
                    ))}
                  </Table>
                </Panel>
              </div>
            )}
          </>
        )
      }}</Load>
    </>
  )
}
