import { useCallback, useEffect, useRef, useState } from 'react'

// eslint-disable-next-line react-refresh/only-export-components
export function useAsync(fn, deps = []) {
  const [tick, setTick] = useState(0)
  const fnRef = useRef(fn)
  const runKey = `${deps.map((d) => String(d)).join('\0')}\0${tick}`
  const [state, set] = useState({ key: null })
  useEffect(() => { fnRef.current = fn })
  useEffect(() => {
    let live = true
    fnRef.current()
      .then((data) => live && set({ key: runKey, data }))
      .catch((error) => live && set({ key: runKey, error }))
    return () => { live = false }
  }, [runKey])
  const reload = useCallback(() => setTick((t) => t + 1), [])
  return state.key === runKey ? { ...state, reload } : { loading: true, reload }
}

export function Load({ state, children }) {
  if (state.loading) return <div className="space-y-3" aria-label="Loading">{[80, 160, 120].map((h) => <div key={h} className="card animate-pulse" style={{ height: h }} />)}</div>
  if (state.error) return <Empty title="Something went wrong" text={state.error.message}><button className="btn" onClick={state.reload}>Try again</button></Empty>
  return children(state.data)
}

export const Empty = ({ title, text, children }) => (
  <div className="card flex flex-col items-center gap-3 p-10 text-center">
    <h2 className="font-semibold">{title}</h2>
    <p className="max-w-md text-sm text-mute">{text}</p>
    {children}
  </div>
)

export const Heading = ({ title, text, children }) => (
  <div className="mb-6 flex flex-wrap items-end justify-between gap-4">
    <div>
      <h1 className="text-3xl font-semibold tracking-[-0.02em]">{title}</h1>
      <p className="mt-1.5 text-sm text-mute">{text}</p>
    </div>
    <div className="flex gap-2">{children}</div>
  </div>
)

export const Panel = ({ title, action, children, className = '' }) => (
  <section className={`card min-w-0 ${className}`}>
    <div className="flex items-center justify-between border-b border-line px-4 py-3">
      <h2 className="text-sm font-semibold">{title}</h2>{action}
    </div>
    {children}
  </section>
)

export const Stats = ({ items }) => (
  <div className="mb-4 grid grid-cols-2 gap-3 md:grid-cols-3 xl:grid-cols-6">
    {items.map(([label, value, tone = '', tip]) => (
      <div key={label} className="card p-4" title={tip}>
        <p className="text-xs text-mute">{label}</p>
        <p className={`mt-1 text-2xl font-semibold tabular-nums ${tone}`}>{value}</p>
      </div>
    ))}
  </div>
)

const TONES = {
  Passed: 'text-ok',
  Completed: 'text-ok',
  Ready: 'text-ok',
  Added: 'text-ok',
  Failed: 'text-hot',
  Error: 'text-hot',
  Deleted: 'text-hot',
  Skipped: 'text-mute',
  Pending: 'text-mute',
  Connected: 'text-mute',
  'Not executed': 'text-mute',
  Running: 'text-warn',
  Modified: 'text-warn',
  Renamed: 'text-warn',
  'Needs attention': 'text-warn',
}
export const Status = ({ value }) => (
  <span className={`inline-flex items-center gap-1.5 text-xs font-medium ${TONES[value] ?? 'text-mute'}`}>
    <span className="h-1.5 w-1.5 rounded-full bg-current" />{value}
  </span>
)

export const Table = ({ head, children }) => (
  <div className="overflow-x-auto"><table className="w-full">
    <thead><tr>{head.map((h) => <th key={h}>{h}</th>)}</tr></thead>
    <tbody>{children}</tbody>
  </table></div>
)

// eslint-disable-next-line react-refresh/only-export-components
export const when = (iso) => (iso ? new Date(iso).toLocaleString('en-GB', { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' }) : 'Never')
