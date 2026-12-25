import { createRoot } from 'react-dom/client'
import { BrowserRouter, HashRouter, Link, Route, Routes } from 'react-router-dom'
import './index.css'
import Layout from './components/Layout'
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
const Router = import.meta.env.MODE === 'single' ? HashRouter : BrowserRouter

createRoot(document.getElementById('root')).render(
  <Router>
    <Routes>
      <Route path="/" element={<Landing />} />
      <Route element={<Layout />}>
        <Route path="dashboard" element={<Dashboard />} />
        <Route path="repositories" element={<Repositories />} />
        <Route path="new-analysis" element={<NewAnalysis />} />
        <Route path="analyses/:id" element={<Results />} />
        <Route path="analyses/:id/execution" element={<Execution />} />
        <Route path="history" element={<History />} />
        <Route path="settings" element={<Settings />} />
        <Route path="*" element={<Empty title="Page not found" text="This page does not exist."><Link className="btn" to="/dashboard">Go to Dashboard</Link></Empty>} />
      </Route>
    </Routes>
  </Router>,
)
