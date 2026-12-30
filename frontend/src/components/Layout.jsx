import { useEffect, useState } from 'react'
import { Link, NavLink, Outlet, useLocation, useNavigate } from 'react-router-dom'
import { getAnalyses, getRepositories } from '../services/api'
import { useAuth } from '../context/AuthContext'
import Logo from './Logo'

const NAV = [['/dashboard', 'Dashboard'], ['/repositories', 'Repositories'], ['/new-analysis', 'New Analysis'], ['/history', 'Analysis History'], ['/settings', 'Settings']]

export default function Layout() {
  const [repos, setRepos] = useState([])
  const [repo, setRepo] = useState('all')
  const [menu, setMenu] = useState(null)
  const [query, setQuery] = useState('')
  const [failed, setFailed] = useState([])
  const { pathname } = useLocation()
  const activeMenu = menu?.path === pathname ? menu.id : null
  const go = useNavigate()
  const { user, logout } = useAuth()
  const initials = user?.name?.split(/\s+/).map((part) => part[0]).slice(0, 2).join('').toUpperCase()

  useEffect(() => {
    getRepositories().then(setRepos).catch(() => {})
    getAnalyses().then((a) => setFailed(a.filter((r) => r.status === 'Failed').slice(0, 3))).catch(() => {})
    window.scrollTo(0, 0)
  }, [pathname])

  const search = (e) => { e.preventDefault(); go(`/history?q=${encodeURIComponent(query)}`) }
  const toggle = (m) => setMenu(activeMenu === m ? null : { path: pathname, id: m })

  return (
    <div className="min-h-screen md:pl-56">
      <aside className={`fixed inset-y-0 left-0 z-30 w-56 border-r border-line bg-ink p-3 ${activeMenu === 'nav' ? '' : 'hidden'} md:block`}>
        <Link to="/" className="block px-3 py-3 text-base font-semibold tracking-tight"><Logo /></Link>
        <nav className="mt-3 space-y-1">
          {NAV.map(([to, label]) => (
            <NavLink key={to} to={to} onClick={() => setMenu(null)} className={({ isActive }) => `flex items-center justify-between rounded-lg px-3 py-2 text-sm transition-colors ${isActive ? 'bg-white/8 text-white' : 'text-mute hover:text-white'}`}>
              {({ isActive }) => <>{label}{isActive && <span className="h-px w-4 bg-hot" />}</>}
            </NavLink>
          ))}
        </nav>
      </aside>

      <header className="sticky top-0 z-20 flex h-14 items-center gap-3 border-b border-line bg-ink/90 px-4 backdrop-blur md:px-8">
        <button className="text-sm md:hidden" onClick={() => toggle('nav')} aria-label="Menu">☰</button>
        <select className="input !w-32 sm:!w-48" value={repo} aria-label="Current repository"
          onChange={(e) => { setRepo(e.target.value); if (!['/dashboard', '/history', '/new-analysis'].includes(pathname)) go('/dashboard') }}>
          <option value="all">All repositories</option>
          {repos.map((r) => <option key={r.id} value={r.id}>{r.name}</option>)}
        </select>
        <form onSubmit={search} className="hidden flex-1 sm:block">
          <input className="input !max-w-sm" placeholder="Search analyses and press Enter" value={query} onChange={(e) => setQuery(e.target.value)} />
        </form>
        <div className="relative ml-auto flex items-center gap-2">
          <button className="btn btn-ghost !h-8 !px-3" onClick={() => toggle('bell')}>Alerts{failed.length > 0 && <span className="h-1.5 w-1.5 rounded-full bg-hot" />}</button>
          <button className="h-8 w-8 rounded-full bg-white text-xs font-semibold text-ink" onClick={() => toggle('user')} aria-label="User profile">{initials}</button>
          {activeMenu === 'bell' && (
            <div className="card absolute right-0 top-11 w-64 p-2 text-sm">
              {failed.length ? failed.map((f) => <Link key={f.id} to={`/analyses/${f.id}`} className="block rounded-md p-2 hover:bg-white/8">{f.id} {f.backendStatus === 'FAILED' ? 'failed' : 'has failing tests'}<br /><span className="text-xs text-mute">{f.repo}</span></Link>) : <p className="p-2 text-mute">No new alerts.</p>}
            </div>
          )}
          {activeMenu === 'user' && (
            <div className="card absolute right-0 top-11 w-48 p-2 text-sm">
              <p className="break-words p-2">{user?.name}<br /><span className="text-xs text-mute">{user?.email}</span></p>
              <Link to="/settings" className="block rounded-md p-2 hover:bg-white/8">Settings</Link>
              <button className="block w-full rounded-md p-2 text-left hover:bg-white/8" onClick={logout}>Log out</button>
            </div>
          )}
        </div>
      </header>

      <main className="mx-auto max-w-7xl p-4 md:p-8"><Outlet context={{ repo }} /></main>
    </div>
  )
}
