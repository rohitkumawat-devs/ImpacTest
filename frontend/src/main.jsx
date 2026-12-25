import { createRoot } from 'react-dom/client'
import { BrowserRouter, HashRouter, Link, Route, Routes } from 'react-router-dom'
import './index.css'
import Layout from './components/Layout'
import ProtectedRoute from './components/ProtectedRoute'
import { AuthProvider } from './context/AuthContext'
import Login from './pages/Login'
import Signup from './pages/Signup'
import { Empty } from './components/ui'
import Landing from './pages/Landing'
import Dashboard from './pages/Dashboard'
import Repositories from './pages/Repositories'
import NewAnalysis from './pages/NewAnalysis'
import Results from './pages/Results'
import Execution from './pages/Execution'
import History from './pages/History'
import Settings from './pages/Settings'

// the single-file preview is opened from disk, so it needs hash URLs
const isSingle = import.meta.env.MODE === 'single'
const routes = (
  <Routes>
    <Route path="/" element={<Landing />} />
    <Route path="login" element={<Login />} />
    <Route path="signup" element={<Signup />} />
    <Route element={<ProtectedRoute />}>
      <Route element={<Layout />}>
        <Route path="dashboard" element={<Dashboard />} />
        <Route path="repositories" element={<Repositories />} />
        <Route path="new-analysis" element={<NewAnalysis />} />
        <Route path="analyses/:id" element={<Results />} />
        <Route path="analyses/:id/execution" element={<Execution />} />
        <Route path="history" element={<History />} />
        <Route path="settings" element={<Settings />} />
      </Route>
    </Route>
    <Route path="*" element={<main className="mx-auto max-w-xl p-8"><Empty title="Page not found" text="This page does not exist."><Link className="btn" to="/">Go to home</Link></Empty></main>} />
  </Routes>
)

createRoot(document.getElementById('root')).render(
  <AuthProvider>
    {isSingle ? <HashRouter>{routes}</HashRouter> : <BrowserRouter>{routes}</BrowserRouter>}
  </AuthProvider>,
)
