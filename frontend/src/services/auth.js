// TEMPORARY MOCK AUTHENTICATION. This is NOT secure and there is no server behind it.
// Accounts and the session live in this tab's sessionStorage and are gone when the tab closes.
// To connect Spring Boot, replace the bodies of signup, login and logout with API calls
// and keep the same signatures: signup/login resolve to { name, email }.
const USERS = 'impactest-mock-users'
const SESSION = 'impactest-mock-session'
const memory = {} // used if the browser blocks sessionStorage

const read = (key, fallback) => {
  try { return JSON.parse(sessionStorage.getItem(key)) ?? fallback } catch { return memory[key] ?? fallback }
}
const write = (key, value) => {
  memory[key] = value
  try {
    if (value === null) sessionStorage.removeItem(key)
    else sessionStorage.setItem(key, JSON.stringify(value))
  } catch { /* the in-memory copy still works until refresh */ }
}

async function digest(text) {
  // browsers only offer crypto.subtle on localhost or HTTPS. This sign-in is a demo,
  // so elsewhere (for example a phone on your Wi-Fi) fall back to a simple checksum.
  if (!globalThis.crypto?.subtle) {
    return `demo-${Array.from(text).reduce((h, c) => (Math.imul(h, 31) + c.codePointAt(0)) | 0, 7)}`
  }
  const bytes = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(text))
  return Array.from(new Uint8Array(bytes), (b) => b.toString(16).padStart(2, '0')).join('')
}

const clean = (email) => email.trim().toLowerCase()

export const getSession = () => read(SESSION, null)

export async function signup({ name, email, password }) {
  const users = read(USERS, [])
  if (users.some((u) => u.email === clean(email))) throw new Error('An account with this email already exists. Log in instead.')
  const user = { name: name.trim(), email: clean(email) }
  write(USERS, [...users, { ...user, hash: await digest(password) }])
  write(SESSION, user)
  return user
}

export async function login({ email, password }) {
  const hash = await digest(password)
  const found = read(USERS, []).find((u) => u.email === clean(email) && u.hash === hash)
  if (!found) throw new Error('Incorrect email or password. New here? Sign up first.')
  const user = { name: found.name, email: found.email }
  write(SESSION, user)
  return user
}

export async function logout() {
  write(SESSION, null)
}
