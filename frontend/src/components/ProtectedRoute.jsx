import { Navigate, Outlet, useLocation } from 'react-router-dom'
import { useAuth } from '../context/AuthContext'

export default function ProtectedRoute() {
  const { user, signedOut } = useAuth()
  const location = useLocation()
  // remember where the visitor was heading, unless they just signed out explicitly
  return user
    ? <Outlet />
    : <Navigate to="/login" replace state={signedOut ? null : { from: location }} />
}
