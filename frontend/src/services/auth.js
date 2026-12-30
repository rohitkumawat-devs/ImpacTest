import axios from 'axios'

const SESSION_KEY = 'impactest-auth-session'
const baseURL = import.meta.env.VITE_API_URL
const authHttp = axios.create({ baseURL, timeout: 15000 })
const memory = { session: null }
const unauthorizedListeners = new Set()

const readRaw = () => {
  try {
    const raw = sessionStorage.getItem(SESSION_KEY)
    return raw ? JSON.parse(raw) : null
  } catch {
    return memory.session
  }
}

const writeRaw = (value) => {
  memory.session = value
  try {
    if (value === null) sessionStorage.removeItem(SESSION_KEY)
    else sessionStorage.setItem(SESSION_KEY, JSON.stringify(value))
  } catch {
    // Keep the in-memory copy when sessionStorage is unavailable.
  }
}

function decodeBase64Url(segment) {
  const padded = segment.replace(/-/g, '+').replace(/_/g, '/').padEnd(
    Math.ceil(segment.length / 4) * 4,
    '=',
  )
  return atob(padded)
}

export function isTokenExpired(token) {
  if (typeof token !== 'string') return true
  const parts = token.split('.')
  if (parts.length !== 3) return true
  try {
    const payload = JSON.parse(decodeBase64Url(parts[1]))
    if (typeof payload?.exp !== 'number') return true
    return payload.exp * 1000 <= Date.now()
  } catch {
    return true
  }
}

function readValidSession() {
  const stored = readRaw()
  if (!stored || !stored.token || !stored.user || isTokenExpired(stored.token)) {
    if (stored !== null) writeRaw(null)
    return null
  }
  return stored
}

export const getSession = () => readValidSession()?.user ?? null
export const getToken = () => readValidSession()?.token ?? null

export function clearSession() {
  writeRaw(null)
}

export function onUnauthorized(listener) {
  unauthorizedListeners.add(listener)
  return () => unauthorizedListeners.delete(listener)
}

export function notifyUnauthorized() {
  for (const listener of unauthorizedListeners) listener()
}

export function extractErrorMessage(error, { authAction = false, fallback = 'Request failed. Please try again.' } = {}) {
  const response = error?.response
  if (response) {
    const data = response.data
    if (typeof data === 'string' && data.trim() && !data.trimStart().startsWith('<')) {
      return data.trim()
    }
    if (data && typeof data === 'object') {
      if (typeof data.message === 'string' && data.message.trim() && data.message !== 'No message available') {
        return data.message.trim()
      }
      if (Array.isArray(data.errors) && data.errors.length > 0) {
        const first = data.errors[0]
        const msg = typeof first === 'string' ? first : first?.defaultMessage
        if (typeof msg === 'string' && msg.trim()) return msg.trim()
      }
    }
    switch (response.status) {
      case 400:
        return 'Please check your input and try again.'
      case 401:
        return authAction
          ? 'Invalid email or password.'
          : 'Your session has expired. Please log in again.'
      case 403:
        return 'You do not have permission to perform this action.'
      case 404:
        return 'The requested resource was not found.'
      case 409:
        return 'This resource already exists.'
      default:
        if (response.status >= 500) {
          return authAction === 'register'
            ? 'Registration failed. If you already have an account, try logging in.'
            : 'Server error. Please try again.'
        }
        return fallback
    }
  }
  if (error?.code === 'ECONNABORTED') {
    return 'Request timed out. Please try again.'
  }
  if (error?.isAxiosError) {
    return 'Unable to reach the server. Check that the backend is running.'
  }
  return error?.message || fallback
}

const clean = (email) => email.trim().toLowerCase()

function ensureApiConfigured() {
  if (!baseURL) {
    throw new Error('Backend API URL is not configured (set VITE_API_URL).')
  }
}

export async function login({ email, password }) {
  ensureApiConfigured()
  try {
    const { data } = await authHttp.post('/auth/login', {
      email: clean(email),
      password,
    })
    if (!data?.token || isTokenExpired(data.token)) {
      throw new Error('Server returned an invalid or expired authentication token.')
    }
    const user = {
      userId: data.userId,
      name: data.name,
      email: data.email,
    }
    writeRaw({ token: data.token, user })
    return user
  } catch (error) {
    throw new Error(extractErrorMessage(error, { authAction: 'login' }), { cause: error })
  }
}

export async function signup({ name, email, password }) {
  ensureApiConfigured()
  try {
    await authHttp.post('/auth/register', {
      name: name.trim(),
      email: clean(email),
      password,
    })
  } catch (error) {
    throw new Error(extractErrorMessage(error, { authAction: 'register' }), { cause: error })
  }

  // Registration does not return a JWT, so log in automatically right after signup.
  try {
    return await login({ email, password })
  } catch (error) {
    throw new Error(
      `Account created, but automatic login failed. Please log in. (${error.message})`,
      { cause: error },
    )
  }
}

export async function logout() {
  clearSession()
}
