import { createContext, useCallback, useContext, useEffect, useState } from 'react'
import * as auth from '../services/auth'

const AuthContext = createContext(null)

export function AuthProvider({ children }) {
  const [user, setUser] = useState(auth.getSession)
  const [signedOut, setSignedOut] = useState(false)

  const clearSignedOut = useCallback(() => setSignedOut(false), [])

  useEffect(() => auth.onUnauthorized(() => {
    setSignedOut(false)
    setUser((prev) => (prev ? null : prev))
  }), [])

  const value = {
    user,
    signedOut,
    clearSignedOut,
    login: async (form) => {
      const next = await auth.login(form)
      setSignedOut(false)
      setUser(next)
      return next
    },
    signup: async (form) => {
      const next = await auth.signup(form)
      setSignedOut(false)
      setUser(next)
      return next
    },
    logout: async () => {
      await auth.logout()
      setSignedOut(true)
      setUser(null)
    },
    // re-reads the stored session; use before running a protected action
    checkSession: () => {
      const current = auth.getSession()
      if (!current) {
        setSignedOut(false)
        setUser(null)
      }
      return Boolean(current)
    },
  }

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>
}

// eslint-disable-next-line react-refresh/only-export-components
export const useAuth = () => useContext(AuthContext)
