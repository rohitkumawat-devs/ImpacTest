import { useState } from 'react'
import { getHealth } from '../services/api'
import { Heading, Load, Panel, useAsync } from '../components/ui'
import { KEY, readSettings as read } from '../services/settings'

const defaults = { explain: true, gitUser: '', defaultBranch: 'main' }

export default function Settings() {
  const health = useAsync(getHealth)
  const [s, setS] = useState(read)
  const [saved, setSaved] = useState('')
  const set = (k, v) => { setS({ ...s, [k]: v }); setSaved('') }
  const save = (e) => {
    e.preventDefault()
    try { localStorage.setItem(KEY, JSON.stringify(s)); setSaved('Saved in this browser.') } catch { setSaved('This browser blocked saving.') }
  }
  return (
    <>
      <Heading title="Settings" text="Preferences and connection status."><button className="btn btn-ghost" onClick={health.reload}>Recheck connections</button></Heading>
      <div className="grid gap-4 lg:grid-cols-2">
        <Panel title="Connections">
          <div className="p-4"><Load state={health}>{(h) => [['Backend', h.backend], ['Database', h.database], ['AI explanations', h.ai]].map(([k, v]) => <div key={k} className="flex justify-between border-b border-line py-3 text-sm last:border-0"><span>{k}</span><span className="text-mute">{v}</span></div>)}</Load></div>
        </Panel>
        <form onSubmit={save} className="card space-y-4 p-5 text-sm">
          <h2 className="font-semibold">Application preferences</h2>
          {[['explain', 'Show AI explanations']].map(([k, label]) => <label key={k} className="flex items-center justify-between">{label}<input type="checkbox" className="accent-white" checked={s[k]} onChange={(e) => set(k, e.target.checked)} /></label>)}
          <h2 className="pt-2 font-semibold">Git configuration</h2>
          <label className="block">Git username<input className="input mt-1.5" value={s.gitUser} onChange={(e) => set('gitUser', e.target.value)} /></label>
          <label className="block">Default base branch<input className="input mt-1.5" value={s.defaultBranch} onChange={(e) => set('defaultBranch', e.target.value)} /></label>
          <button className="btn">Save settings</button>
          {saved && <p className="text-mute" role="status">{saved}</p>}
        </form>
      </div>
    </>
  )
}
