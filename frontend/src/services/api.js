import axios from 'axios'
import { repositories, reports, buildReport } from '../data/mock'

// Set VITE_API_URL to use the Spring Boot backend; otherwise mock data is served.
const baseURL = import.meta.env.VITE_API_URL
const http = axios.create({ baseURL, timeout: 15000 })
const mock = (value) => new Promise((r) => setTimeout(() => r(structuredClone(value)), 250))
const data = (req) => req.then((r) => r.data)

const withStats = (repo) => ({ ...repo, lastAnalyzed: reports.find((r) => r.repoId === repo.id)?.date ?? null, runs: reports.filter((r) => r.repoId === repo.id).length })

export const getRepositories = () => (baseURL ? data(http.get('/repositories')) : mock(repositories.map(withStats)))
export const getAnalyses = () => (baseURL ? data(http.get('/analyses')) : mock(reports))

export function getAnalysis(id) {
  if (baseURL) return data(http.get(`/analyses/${id}`))
  const found = reports.find((r) => r.id === id)
  return found ? mock(found) : Promise.reject(new Error(`Analysis ${id} was not found.`))
}

export function addRepository(url) {
  if (baseURL) return data(http.post('/repositories', { url }))
  const key = (u) => u.toLowerCase().replace(/\/+$/, '').replace(/\.git$/, '')
  if (repositories.some((r) => key(r.url) === key(url))) return Promise.reject(new Error('This repository is already connected.'))
  const name = url.replace(/\/+$/, '').split('/').pop().replace(/\.git$/, '')
  const repo = { id: `repo-${Date.now()}`, name, url, language: 'Java', branch: 'main', status: 'Not analyzed' }
  repositories.push(repo)
  return mock(withStats(repo))
}

export function startAnalysis({ repoId, base, target }) {
  if (baseURL) return data(http.post('/analyses', { repoId, base, target }))
  // mock: reuse the repository's sample project
  const sample = ['shop', 'auth', 'stock'].includes(repoId) ? repoId : null
  if (!sample) return Promise.reject(new Error('Mock mode has no source code for newly connected repositories. Choose a sample repository, or connect the backend.'))
  const now = new Date()
  const local = new Date(now - now.getTimezoneOffset() * 60000).toISOString().slice(0, 16)
  const report = { ...buildReport(["new", repoId, target, Math.random().toString(16).slice(2, 9), local, true]), base }
  report.id = `A-${Math.max(...reports.map((r) => +r.id.slice(2))) + 1}`
  reports.unshift(report)
  return mock(report)
}

export const getHealth = () => (baseURL
  ? data(http.get('/health'))
  : mock({ backend: 'Mock mode', database: 'Not connected', ai: 'Not configured' }))
