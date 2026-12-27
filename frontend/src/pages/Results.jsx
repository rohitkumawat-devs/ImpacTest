import { Link, useParams } from 'react-router-dom'
import { getAnalysis } from '../services/api'
import { readSettings } from '../services/settings'
import Graph from '../components/Graph'
import { Heading, Load, Panel, Stats, Status, Table, useAsync, when } from '../components/ui'

export default function Results() {
  const { id } = useParams()
  const state = useAsync(() => getAnalysis(id), [id])
  return (
    <Load state={state}>{(r) => (
      <>
        <Heading title={`Analysis ${r.id}`} text={`${r.repo} · ${r.base} → ${r.branch} · ${r.commit} · ${when(r.date)}`}>
          <Link to="execution" className="btn">Test execution →</Link>
        </Heading>
        <Stats items={[
          ['Files changed', r.totals.files], ['Classes affected', r.totals.affected, 'text-warn', 'Changed class plus its dependents'],
          ['Tests selected', r.totals.selected], ['Tests skipped', r.totals.skipped, 'text-mute'],
          ['Passed', r.totals.passed, 'text-ok'], ['Failed', r.totals.failed, r.totals.failed ? 'text-hot' : ''],
        ]} />
        <div className="grid gap-4 xl:grid-cols-3">
          <Panel title="Dependency graph" className={readSettings().explain ? 'xl:col-span-2' : 'xl:col-span-3'}><Graph report={r} /></Panel>
          {readSettings().explain && <Panel title="AI explanation" action={<span className="text-xs text-mute">Explains, never selects</span>}>
            <div className="space-y-4 p-4 text-sm leading-6">
              {[['Why these tests', r.ai.why], ['What changed', r.ai.changed], ['Potential impact', r.ai.impact], ['Failure explanation', r.ai.failure]].filter(([, v]) => v).map(([k, v]) => (
                <div key={k}><h3 className={`text-xs ${k.startsWith('Failure') ? 'text-hot' : 'text-mute'}`}>{k}</h3><p>{v}</p></div>
              ))}
            </div>
          </Panel>}
          <Panel title="Changed files" className="xl:col-span-3">
            <Table head={['File', 'Change', 'Changed methods']}>
              {r.files.map((f) => <tr key={f.file}><td className="font-mono">{f.file}</td><td><Status value={f.type} /></td><td className="font-mono text-mute">{f.methods.join(', ')}</td></tr>)}
            </Table>
          </Panel>
          <Panel title="Selected tests" className="xl:col-span-3">
            <Table head={['Test class', 'Production class', 'Selection reason', 'Status']}>
              {r.selected.map((t) => <tr key={t.test}><td className="font-mono">{t.test}</td><td className="font-mono text-mute">{t.prod}</td><td className="!whitespace-normal">{t.reason}</td><td><Status value={t.status} /></td></tr>)}
            </Table>
          </Panel>
          <Panel title="Skipped tests" className="xl:col-span-3">
            <Table head={['Test class', 'Reason not selected']}>
              {r.skipped.map((t) => <tr key={t.test}><td className="font-mono">{t.test}</td><td className="!whitespace-normal text-mute">{t.reason}</td></tr>)}
            </Table>
          </Panel>
        </div>
      </>
    )}</Load>
  )
}
