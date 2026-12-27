import { useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import Vortex from '../components/Vortex'
import Logo from '../components/Logo'

const BANDS = [0.466, 0.575, 0.673, 0.772]
const fmt = (n) => n.toLocaleString('en-US')

export default function Landing() {
  const [hover, setHover] = useState(null)
  const [total, setTotal] = useState(48244)

  useEffect(() => {
    const id = setInterval(() => setTotal((n) => n + 1), 1400)
    return () => clearInterval(id)
  }, [])

  const counts = [total, 6937, 3121, 128]
  const names = ['Tests analyzed', 'Reached by a change', 'Selected to run', 'Failed']
  const sub = (i) => i === 0
    ? 'Demo data, counting live'
    : `${((counts[i] / counts[i - 1]) * 100).toFixed(1)}% ${['of analyzed', 'of reached', 'of selected'][i - 1]} · ${fmt(counts[i - 1] - counts[i])} ${['untouched', 'skipped', 'passed'][i - 1]}`
  const lit = hover ?? 0

  const onMove = (e) => {
    const box = e.currentTarget.getBoundingClientRect()
    if (box.width < 768) return
    const x = (e.clientX - box.left) / box.width
    const y = (e.clientY - box.top) / box.height
    const i = BANDS.findIndex((b) => Math.abs(y - b) < 0.048)
    setHover(i >= 0 && x > 0.48 ? i : null)
  }

  return (
    <main className="relative flex min-h-[100svh] flex-col overflow-hidden bg-ink md:block md:h-[100svh] md:min-h-[640px]"
      onMouseMove={onMove} onMouseLeave={() => setHover(null)}>
      <div className="absolute inset-x-0 top-0 h-[100svh] opacity-45 md:h-full md:opacity-100">
        <Vortex bands={BANDS} active={hover} />
      </div>

      <Link to="/dashboard" className="absolute left-8 top-7 z-10 text-lg font-semibold tracking-tight"><Logo /></Link>

      <header className="relative z-10 px-8 pt-24 md:absolute md:left-0 md:top-[100px] md:pt-0">
        <h1 className="text-[34px] font-semibold leading-[1.04] tracking-[-0.02em] [text-shadow:0_2px_24px_#0a0a0a] sm:text-5xl sm:leading-[50px]">
          Run only the tests<br />your change breaks.
        </h1>
        <p className="mt-5 max-w-[330px] text-base leading-[26px] text-mute [text-shadow:0_1px_8px_#0a0a0a]">
          See what each commit touches, what depends on it, and which tests are worth running.
        </p>
      </header>

      <ol className="relative z-10 mt-auto space-y-4 px-8 pt-[34svh] md:static md:space-y-0 md:p-0">
        {names.map((name, i) => (
          <li key={name} tabIndex={0} onFocus={() => setHover(i)} onBlur={() => setHover(null)} onClick={() => setHover(i)}
            style={{ '--y': `${BANDS[i] * 100}%` }}
            className="md:absolute md:right-8 md:top-[var(--y)] md:w-[224px] md:-translate-y-1/2 lg:w-[232px]">
            <span className={`absolute -left-[54px] top-[19px] hidden h-px transition-all duration-300 md:block ${lit === i ? 'w-4 translate-x-[18px] bg-hot' : 'w-[34px] bg-white/15'} ${lit === i && hover !== null ? '!w-[38px] !translate-x-0' : ''}`} />
            <div className={`flex justify-between text-sm font-semibold transition-colors duration-300 ${lit === i ? 'text-white' : 'text-mute'}`}>
              <span>{name}</span><span className="tabular-nums">{fmt(counts[i])}</span>
            </div>
            <p className={`mt-0.5 text-xs leading-5 transition-colors duration-300 ${hover === i && i > 0 ? 'text-hot' : 'text-mute'}`}>{sub(i)}</p>
          </li>
        ))}
      </ol>

      <div className="relative z-10 flex items-center gap-6 px-8 py-10 md:absolute md:bottom-10 md:left-0 md:py-0">
        <Link to="/new-analysis" className="btn !h-12 !px-7">Start analysis</Link>
        <Link to="/analyses/A-1048" className="group text-[13px] font-semibold">
          Open a live report <span className="ml-2 inline-block transition-transform group-hover:translate-x-1">→</span>
        </Link>
      </div>
    </main>
  )
}
