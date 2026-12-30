import { useState } from 'react'
import { Link, useOutletContext, useSearchParams } from 'react-router-dom'
import { getAnalyses } from '../services/api'
import { Empty, Heading, Load, Panel, Status, Table, useAsync, when } from '../components/ui'

const show = (value) => (value == null ? '—' : value)

export default function History() {
  const state = useAsync(getAnalyses)
  const { repo } = useOutletContext()
  const [params, setParams] = useSearchParams()
  const q = params.get('q') ?? ''
  const [picked, setPicked] = useState([])
  const pick = (id) => setPicked((p) => (p.includes(id) ? p.filter((x) => x !== id) : [...p, id].slice(-2)))

  return (
    <>
      <Heading title="Analysis History" text="Every previous run. Tick two to compare them." />
      <input className="input mb-4 !max-w-sm" placeholder="Filter by ID, repository, branch or commit" value={q} onChange={(e) => setParams(e.target.value ? { q: e.target.value } : {}, { replace: true })} />
      <Load state={state}>{(all) => {
        const rows = all.filter((r) => (repo === 'all' || String(r.repoId) === repo) && `${r.id} ${r.repo} ${r.base ?? ''} ${r.branch ?? ''} ${r.commit ?? ''} ${r.status}`.toLowerCase().includes(q.toLowerCase()))
        const [a, b] = picked.map((id) => all.find((r) => r.id === id))
        return (
          <>
            {a && b && (
              <Panel title="Comparison" className="mb-4" action={<button className="text-xs text-mute" onClick={() => setPicked([])}>Clear</button>}>
                <Table head={['Metric', a.id, b.id]}>
                  <tr><td className="text-mute">Repository</td><td>{a.repo}</td><td>{b.repo}</td></tr>
                  {['files', 'affected', 'selected', 'skipped', 'passed', 'failed'].map((k) => <tr key={k}><td className="capitalize text-mute">{k}</td><td>{show(a.totals?.[k])}</td><td>{show(b.totals?.[k])}</td></tr>)}
                </Table>
              </Panel>
            )}
            {!rows.length ? <Empty title="No matching analyses" text="Try a different search or repository."><button className="btn btn-ghost" onClick={() => setParams({})}>Clear search</button></Empty> : (
              <div className="card">
                <Table head={['', 'Analysis ID', 'Repository', 'Branch', 'Commit', 'Files', 'Selected', 'Status', 'Date and time', '']}>
                  {rows.map((r) => (
                    <tr key={r.id} className="hover:bg-white/3">
                      <td><input type="checkbox" className="accent-white" checked={picked.includes(r.id)} onChange={() => pick(r.id)} aria-label={`Compare ${r.id}`} /></td>
                      <td className="font-mono">{r.id}</td>
                      <td>{r.repo}</td>
                      <td className="text-mute">{r.branch}</td>
                      <td className="font-mono text-mute">{r.commit || '—'}</td>
                      <td>{show(r.totals?.files)}</td>
                      <td>{show(r.totals?.selected)}</td>
                      <td><Status value={r.status} /></td>
                      <td className="text-mute">{r.date ? when(r.date) : '—'}</td>
                      <td><Link to={`/analyses/${r.id}`}>View report →</Link></td>
                    </tr>
                  ))}
                </Table>
              </div>
            )}
          </>
        )
      }}</Load>
    </>
  )
}
