import { Link, useParams } from 'react-router-dom'
import { getAnalysis } from '../services/api'
import { readSettings } from '../services/settings'
import Graph from '../components/Graph'
import { Empty, Heading, Load, Panel, Stats, Status, Table, useAsync, when } from '../components/ui'

const show = (value) => (value == null ? '—' : value)

export default function Results() {
  const { id } = useParams()
  const state = useAsync(() => getAnalysis(id), [id])
  const showAi = readSettings().explain

  return (
    <Load state={state}>{(r) => {
      const subtitle = [
        r.repo,
        `${r.base} → ${r.branch}`,
        r.commit,
        r.date ? when(r.date) : null,
      ].filter(Boolean).join(' · ')

      const isPendingOrRunning = r.isLive && (r.backendStatus === 'PENDING' || r.backendStatus === 'RUNNING')
      const isFailed = r.isLive && r.backendStatus === 'FAILED'
      const impactedEntries = r.impactedClasses
        ? Object.entries(r.impactedClasses).sort(([nameA, distA], [nameB, distB]) => (distA - distB) || nameA.localeCompare(nameB))
        : null

      return (
        <>
          <Heading title={`Analysis ${r.id}`} text={subtitle}>
            <Status value={r.status} />
            {!isPendingOrRunning && !isFailed && <Link to="execution" className="btn">Test execution →</Link>}
          </Heading>

          {isPendingOrRunning && (
            <Empty
              title={`Analysis is ${r.backendStatus.toLowerCase()}`}
              text="The backend is still processing this analysis. Refresh to check the latest status."
            >
              <button className="btn" onClick={state.reload}>Refresh status</button>
              <Link to="/history" className="btn btn-ghost">Back to history</Link>
            </Empty>
          )}

          {isFailed && (
            <Panel title="Failure details" className="mb-4">
              <div className="space-y-4 p-5">
                <p className="text-sm text-hot" role="alert">{r.errorMessage || 'Analysis failed without an error message.'}</p>
                <div className="flex flex-wrap gap-2">
                  <Link to="/new-analysis" className="btn">New Analysis</Link>
                  <Link to="/history" className="btn btn-ghost">Back to history</Link>
                </div>
              </div>
            </Panel>
          )}

          {!isPendingOrRunning && !isFailed && (
            <>
              <Stats items={[
                ['Files changed', show(r.totals?.files)],
                ['Classes affected', show(r.totals?.affected), 'text-warn', 'Changed class plus its dependents'],
                ['Tests selected', show(r.totals?.selected)],
                ['Tests skipped', show(r.totals?.skipped), 'text-mute'],
                ['Passed', show(r.totals?.passed), r.totals?.passed != null ? 'text-ok' : 'text-mute'],
                ['Failed', show(r.totals?.failed), r.totals?.failed ? 'text-hot' : (r.totals?.failed == null ? 'text-mute' : '')],
              ]} />

              <div className="grid gap-4 xl:grid-cols-3">
                <Panel title="Dependency graph" className={showAi && r.ai ? 'xl:col-span-2' : 'xl:col-span-3'}>
                  <Graph report={r} />
                </Panel>

                {showAi && r.ai && (
                  <Panel title="AI explanation" action={<span className="text-xs text-mute">Explains, never selects</span>}>
                    <div className="space-y-4 p-4 text-sm leading-6">
                      {[['Why these tests', r.ai.why], ['What changed', r.ai.changed], ['Potential impact', r.ai.impact], ['Failure explanation', r.ai.failure]].filter(([, v]) => v).map(([k, v]) => (
                        <div key={k}><h3 className={`text-xs ${k.startsWith('Failure') ? 'text-hot' : 'text-mute'}`}>{k}</h3><p>{v}</p></div>
                      ))}
                    </div>
                  </Panel>
                )}

                {r.warnings?.length > 0 && (
                  <Panel title="Warnings" className="xl:col-span-3">
                    <ul className="space-y-2 p-4 text-sm text-warn">
                      {r.warnings.map((w, i) => <li key={`${i}-${w}`}>{w}</li>)}
                    </ul>
                  </Panel>
                )}

                <Panel title="Changed files" className="xl:col-span-3">
                  {!r.files?.length ? (
                    <p className="p-4 text-sm text-mute">{r.files ? 'No changed files detected.' : 'Changed file details are not available.'}</p>
                  ) : (
                    <Table head={['File', 'Change', 'Changed methods']}>
                      {r.files.map((f) => (
                        <tr key={`${f.file}-${f.type}`}>
                          <td className="font-mono">{f.oldFile ? `${f.oldFile} → ${f.file}` : f.file}</td>
                          <td><Status value={f.type} /></td>
                          <td className="font-mono text-mute">{f.methods ? f.methods.join(', ') : '—'}</td>
                        </tr>
                      ))}
                    </Table>
                  )}
                </Panel>

                {r.isLive && (
                  <Panel title="Impacted classes" className="xl:col-span-3">
                    {!impactedEntries?.length ? (
                      <p className="p-4 text-sm text-mute">{impactedEntries ? 'No impacted classes reported.' : 'Impacted class details are not available.'}</p>
                    ) : (
                      <Table head={['Class', 'Dependency distance']}>
                        {impactedEntries.map(([className, distance]) => (
                          <tr key={className}>
                            <td className="font-mono">{className}</td>
                            <td className="tabular-nums text-mute">{distance}</td>
                          </tr>
                        ))}
                      </Table>
                    )}
                  </Panel>
                )}

                <Panel title="Selected tests" className="xl:col-span-3">
                  {!r.selected?.length ? (
                    <p className="p-4 text-sm text-mute">{r.selected ? 'No tests were selected.' : 'Selected test details are not available.'}</p>
                  ) : r.isLive ? (
                    <Table head={['Test class', 'Priority', 'Distance', 'Selection reason', 'Status']}>
                      {r.selected.map((t) => (
                        <tr key={t.test}>
                          <td className="font-mono">{t.test}</td>
                          <td>{t.priority}</td>
                          <td className="tabular-nums text-mute">{show(t.dependencyDistance)}</td>
                          <td className="!whitespace-normal">{t.reason}</td>
                          <td><Status value={t.status} /></td>
                        </tr>
                      ))}
                    </Table>
                  ) : (
                    <Table head={['Test class', 'Production class', 'Selection reason', 'Status']}>
                      {r.selected.map((t) => (
                        <tr key={t.test}>
                          <td className="font-mono">{t.test}</td>
                          <td className="font-mono text-mute">{t.prod}</td>
                          <td className="!whitespace-normal">{t.reason}</td>
                          <td><Status value={t.status} /></td>
                        </tr>
                      ))}
                    </Table>
                  )}
                </Panel>

                <Panel title="Skipped tests" className="xl:col-span-3">
                  {r.isLive ? (
                    <p className="p-4 text-sm text-mute">
                      {r.totals?.skipped != null
                        ? `${r.totals.skipped} test class${r.totals.skipped === 1 ? '' : 'es'} skipped. Individual skipped class names and reasons are not currently returned by the backend.`
                        : 'Skipped test details are not available.'}
                    </p>
                  ) : (
                    <Table head={['Test class', 'Reason not selected']}>
                      {r.skipped.map((t) => <tr key={t.test}><td className="font-mono">{t.test}</td><td className="!whitespace-normal text-mute">{t.reason}</td></tr>)}
                    </Table>
                  )}
                </Panel>
              </div>
            </>
          )}
        </>
      )
    }}</Load>
  )
}
