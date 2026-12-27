import { useEffect, useRef, useState } from 'react'
import { Link, Navigate, useLocation, useNavigate } from 'react-router-dom'
import { useAuth } from '../context/AuthContext'
import Logo from './Logo'
import { playWelcome } from './welcome'

const FIELDS = {
  name: { label: 'Full name', type: 'text', autoComplete: 'name' },
  email: { label: 'Email', type: 'email', autoComplete: 'email' },
  password: { label: 'Password', type: 'password', autoComplete: 'current-password' },
  confirm: { label: 'Confirm password', type: 'password', autoComplete: 'new-password' },
}

const PROVIDERS = { github: 'GitHub', google: 'Google' }
const API = import.meta.env.VITE_API_URL

function validate(values, isSignup) {
  const errors = {}
  if (isSignup && values.name.trim().length < 2) errors.name = 'Enter your full name.'
  if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(values.email.trim())) errors.email = 'Enter a valid email address.'
  if (!values.password) errors.password = 'Enter your password.'
  else if (isSignup && values.password.length < 8) errors.password = 'Use at least 8 characters.'
  if (isSignup && values.confirm !== values.password) errors.confirm = 'Passwords do not match.'
  return errors
}

export default function AuthForm({ mode }) {
  const isSignup = mode === 'signup'
  const { user, login, signup, clearSignedOut } = useAuth()
  const { state } = useLocation()
  const [values, setValues] = useState({ name: '', email: '', password: '', confirm: '' })
  const [errors, setErrors] = useState({})
  const [failure, setFailure] = useState('')
  const [busy, setBusy] = useState(false)
  const [leaving, setLeaving] = useState(false)
  const inFlight = useRef(false)
  const navigate = useNavigate()

  useEffect(() => {
    clearSignedOut()
  }, [clearSignedOut])

  const from = state?.from
  const fromPath = from?.pathname && !['/login', '/signup'].includes(from.pathname)
    ? `${from.pathname}${from.search || ''}${from.hash || ''}`
    : null
  // both login and signup return to the originally requested destination (or /dashboard if none)
  const target = fromPath ?? '/dashboard'

  // after a successful login: play the welcome screen, then change page while it covers the view
  useEffect(() => {
    if (!leaving || !user) return
    const delay = playWelcome(user.name, isSignup)
    const id = setTimeout(() => navigate(target, { replace: true }), delay)
    return () => clearTimeout(id)
  }, [leaving, user, isSignup, navigate, target])

  // a signed-in user who opens this page is sent on straight away
  if (user && !busy) return <Navigate to={target} replace />

  const submit = async (e) => {
    e.preventDefault()
    if (inFlight.current) return
    const found = validate(values, isSignup)
    setErrors(found)
    setFailure('')
    if (Object.keys(found).length) return
    inFlight.current = true
    setBusy(true)
    try { await (isSignup ? signup : login)(values); setLeaving(true) }
    catch (err) { inFlight.current = false; setFailure(err.message); setBusy(false) }
  }

  // OAuth needs a server. These are Spring Security's default start URLs.
  const oauth = (id) => {
    if (!API) return setFailure(`${PROVIDERS[id]} sign-in is not connected yet. Use email for now.`)
    window.location.assign(new URL(`/oauth2/authorization/${id}`, new URL(API, window.location.origin)))
  }

  const names = isSignup ? ['name', 'email', 'password', 'confirm'] : ['email', 'password']

  return (
    <main className={`auth-page ${isSignup ? 'auth-from-right' : 'auth-from-left'} ${leaving ? 'auth-leaving' : ''} flex min-h-[100svh] flex-col items-center justify-center overflow-x-hidden px-4 py-10`}>
      <Link to="/" className="auth-logo mb-8 text-base font-semibold tracking-tight"><Logo /></Link>
      <form onSubmit={submit} noValidate className="auth-card card relative w-full max-w-sm space-y-4 p-6">
        <div>
          <h1 className="text-2xl font-semibold tracking-[-0.02em]">{isSignup ? 'Create your account' : 'Log in'}</h1>
          <p className="mt-1.5 text-sm text-mute">{from ? 'Log in or sign up to continue.' : 'Analyze changes and run the tests that matter.'}</p>
        </div>
        <div className="space-y-2">
          {Object.entries(PROVIDERS).map(([id, name]) => (
            <button key={id} type="button" className="btn btn-ghost w-full" onClick={() => oauth(id)}>Continue with {name}</button>
          ))}
        </div>
        <div className="flex items-center gap-3 text-xs text-mute">
          <span className="h-px flex-1 bg-line" />or<span className="h-px flex-1 bg-line" />
        </div>
        {names.map((key) => (
          <div key={key}>
            <label htmlFor={key} className="text-sm font-medium">{FIELDS[key].label}</label>
            <input id={key} {...FIELDS[key]} {...(isSignup && key === 'password' && { autoComplete: 'new-password' })}
              className={`input mt-1.5 ${errors[key] ? '!border-hot' : ''}`}
              value={values[key]} onChange={(e) => setValues({ ...values, [key]: e.target.value })}
              aria-invalid={Boolean(errors[key])} aria-describedby={errors[key] ? `${key}-error` : undefined} />
            {errors[key] && <p id={`${key}-error`} className="mt-1 text-xs text-hot">{errors[key]}</p>}
          </div>
        ))}
        {failure && <p role="alert" className="text-sm text-hot">{failure}</p>}
        {/* handled on click too (guarded by inFlight ref): embedded previews can block native form submission */}
        <button type="submit" className="btn w-full" onClick={submit} disabled={busy}>{busy ? <><span className="auth-spinner" />Please wait…</> : isSignup ? 'Sign up' : 'Log in'}</button>
        <p className="text-center text-sm text-mute">
          {isSignup ? 'Already have an account?' : 'New to ImpacTest?'}{' '}
          <Link to={isSignup ? '/login' : '/signup'} state={state} className="font-semibold text-white">{isSignup ? 'Log in' : 'Sign up'}</Link>
        </p>
        <p className="border-t border-line pt-3 text-xs text-mute">Demo sign-in only. Accounts are stored in this browser tab and are not secure. Do not use a real password.</p>
      </form>
    </main>
  )
}
