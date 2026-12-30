import axios from 'axios'
import { repositories, reports, buildReport } from '../data/mock'
import { clearSession, extractErrorMessage, getToken, notifyUnauthorized } from './auth'
import { readSettings } from './settings'

// Set VITE_API_URL to use the Spring Boot backend; otherwise mock data is served.
const baseURL = import.meta.env.VITE_API_URL
const http = axios.create({ baseURL, timeout: 15000 })

http.interceptors.request.use((config) => {
  const token = getToken()
  if (token) {
    config.headers = config.headers ?? {}
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

http.interceptors.response.use(
  (response) => response,
  (error) => {
    const status = error?.response?.status
    const requestUrl = String(error?.config?.url ?? '')
    const isAuthEndpoint =
      requestUrl.includes('/auth/login') || requestUrl.includes('/auth/register')

    if (status === 401 && !isAuthEndpoint) {
      clearSession()
      notifyUnauthorized()
    }
    return Promise.reject(new Error(extractErrorMessage(error)))
  },
)

const mock = (value) => new Promise((r) => setTimeout(() => r(structuredClone(value)), 250))
const data = (req) => req.then((r) => r.data)

const withStats = (repo) => ({ ...repo, lastAnalyzed: reports.find((r) => r.repoId === repo.id)?.date ?? null, runs: reports.filter((r) => r.repoId === repo.id).length })

const extractRepoName = (url) =>
  url.trim().replace(/\/+$/, '').split('/').pop().replace(/\.git$/, '')

const adaptRepository = (repo) => ({
  id: String(repo.id),
  name: repo.name,
  url: repo.url,
  branch: repo.defaultBranch || 'main',
  language: '—',
  status: 'Connected',
  runs: null,
  lastAnalyzed: null,
})

const formatEnumLabel = (value) => {
  if (!value || typeof value !== 'string') return '—'
  return value.charAt(0).toUpperCase() + value.slice(1).toLowerCase()
}

const adaptAnalysis = (raw) => {
  const backendStatus = raw?.status ?? null
  const summary = raw?.summary ?? null
  const hasExecutionResults = Array.isArray(raw?.executionResults) && raw.executionResults.length > 0
  const summaryShowsExecution = Boolean(summary && (summary.passedTests > 0 || summary.failedTests > 0))
  const testsExecuted = hasExecutionResults || summaryShowsExecution

  let displayStatus = '—'
  if (backendStatus === 'PENDING') displayStatus = 'Pending'
  else if (backendStatus === 'RUNNING') displayStatus = 'Running'
  else if (backendStatus === 'FAILED') displayStatus = 'Failed'
  else if (backendStatus === 'COMPLETED') {
    if (testsExecuted) displayStatus = summary?.failedTests > 0 ? 'Failed' : 'Passed'
    else displayStatus = 'Completed'
  }

  const executionResults = Array.isArray(raw?.executionResults)
    ? raw.executionResults.map((item) => ({
        testClass: item.testClass,
        status: formatEnumLabel(item.status),
        testsRun: item.testsRun ?? 0,
        failures: item.failures ?? 0,
        errors: item.errors ?? 0,
        skipped: item.skipped ?? 0,
        executionTimeMs: item.executionTimeMs ?? 0,
        errorMessage: item.errorMessage ?? null,
      }))
    : null

  const executionByClass = new Map(
    (executionResults ?? []).map((item) => [item.testClass, item]),
  )

  const files = Array.isArray(raw?.changedFiles)
    ? raw.changedFiles.map((file) => ({
        file: file.filePath,
        type: formatEnumLabel(file.changeType),
        oldFile: file.oldFilePath ?? null,
        methods: null,
      }))
    : null

  const impactedClasses =
    raw?.impactedClasses && typeof raw.impactedClasses === 'object' && !Array.isArray(raw.impactedClasses)
      ? raw.impactedClasses
      : null

  const selected = Array.isArray(raw?.selectedTests)
    ? raw.selectedTests.map((test) => {
        const exec = executionByClass.get(test.testClass)
        return {
          test: test.testClass,
          priority: formatEnumLabel(test.priority),
          dependencyDistance: test.dependencyDistance ?? null,
          reason: test.reason || '—',
          status: exec ? exec.status : 'Not executed',
          prod: null,
          cases: null,
        }
      })
    : null

  const totals = summary
    ? {
        files: files ? files.length : null,
        affected: impactedClasses ? Object.keys(impactedClasses).length : null,
        totalTests: summary.totalTestClassesInRepo ?? null,
        selected: summary.selectedTestCount ?? null,
        skipped: summary.skippedTestCount ?? null,
        passed: testsExecuted ? (summary.passedTests ?? 0) : null,
        failed: testsExecuted ? (summary.failedTests ?? 0) : null,
      }
    : null

  return {
    isLive: true,
    id: raw?.id != null ? String(raw.id) : '',
    repoId: raw?.repoId != null ? String(raw.repoId) : '',
    repo: raw?.repoName || '—',
    base: raw?.base || '—',
    branch: raw?.target || '—',
    target: raw?.target || '—',
    commit: null,
    date: raw?.createdAt ?? raw?.startedAt ?? raw?.completedAt ?? null,
    createdAt: raw?.createdAt ?? null,
    startedAt: raw?.startedAt ?? null,
    completedAt: raw?.completedAt ?? null,
    backendStatus,
    status: displayStatus,
    errorMessage: raw?.errorMessage ?? null,
    summary,
    warnings: Array.isArray(raw?.warnings) ? raw.warnings : null,
    files,
    impactedClasses,
    dependencyEdges: Array.isArray(raw?.dependencyEdges) ? raw.dependencyEdges : null,
    selected,
    skipped: null,
    executionResults,
    testsExecuted,
    totals,
    duration: testsExecuted ? (summary?.totalExecutionTimeMs ?? null) : null,
    classes: null,
    ai: null,
  }
}

export const getRepositories = () => (baseURL
  ? data(http.get('/repositories')).then((list) => (Array.isArray(list) ? list.map(adaptRepository) : []))
  : mock(repositories.map(withStats)))
export const getAnalyses = () => (baseURL
  ? data(http.get('/analyses')).then((list) => (Array.isArray(list) ? list.map(adaptAnalysis) : []))
  : mock(reports))

export function getAnalysis(id) {
  if (baseURL) return data(http.get(`/analyses/${encodeURIComponent(String(id))}`)).then(adaptAnalysis)
  const found = reports.find((r) => r.id === id)
  return found ? mock(found) : Promise.reject(new Error(`Analysis ${id} was not found.`))
}

export const AI_EXPLANATION_TIMEOUT_MS = 40000

export function explainAnalysis(id) {
  const normalizedId = String(id ?? '').trim()
  if (!normalizedId) {
    return Promise.reject(new Error('A valid analysis ID is required.'))
  }
  if (baseURL) {
    return data(
      http.post(`/analyses/${encodeURIComponent(normalizedId)}/explanation`, null, {
        timeout: AI_EXPLANATION_TIMEOUT_MS,
      }),
    )
  }
  const found = reports.find((r) => r.id === normalizedId)
  if (found?.ai) return mock(found.ai)
  return Promise.reject(new Error('No AI explanation is available for this mock analysis.'))
}

export function addRepository(url, { name, defaultBranch } = {}) {
  const normalizedUrl = url.trim()
  const resolvedName = (name ?? extractRepoName(normalizedUrl)).trim()
  const resolvedBranch = (defaultBranch ?? readSettings().defaultBranch ?? 'main').trim() || 'main'
  if (baseURL) {
    return data(http.post('/repositories', {
      name: resolvedName,
      url: normalizedUrl,
      defaultBranch: resolvedBranch,
    })).then(adaptRepository)
  }
  const key = (u) => u.toLowerCase().replace(/\/+$/, '').replace(/\.git$/, '')
  if (repositories.some((r) => key(r.url) === key(normalizedUrl))) return Promise.reject(new Error('This repository is already connected.'))
  const repo = { id: `repo-${Date.now()}`, name: resolvedName, url: normalizedUrl, language: 'Java', branch: resolvedBranch, status: 'Not analyzed' }
  repositories.push(repo)
  return mock(withStats(repo))
}

export const ANALYSIS_POLL_INTERVAL_MS = 2000
const MAX_CONSECUTIVE_POLL_ERRORS = 5

export function startAnalysis({ repoId, base, target }) {
  const trimmedBase = String(base ?? '').trim()
  const trimmedTarget = String(target ?? '').trim()

  if (baseURL) {
    const numericRepoId = Number(repoId)
    if (!Number.isInteger(numericRepoId) || numericRepoId <= 0) {
      return Promise.reject(new Error('Please select a valid repository.'))
    }
    if (!trimmedBase || !trimmedTarget) {
      return Promise.reject(new Error('Base and target references are required.'))
    }
    return data(http.post('/analyses', {
      repoId: numericRepoId,
      base: trimmedBase,
      target: trimmedTarget,
    })).then((created) => {
      if (created?.id == null) {
        throw new Error('Server did not return an analysis ID.')
      }
      return created
    })
  }
  // mock: reuse the repository's sample project
  const sample = ['shop', 'auth', 'stock'].includes(repoId) ? repoId : null
  if (!sample) return Promise.reject(new Error('Mock mode has no source code for newly connected repositories. Choose a sample repository, or connect the backend.'))
  const now = new Date()
  const local = new Date(now - now.getTimezoneOffset() * 60000).toISOString().slice(0, 16)
  const report = { ...buildReport(["new", repoId, trimmedTarget, Math.random().toString(16).slice(2, 9), local, true]), base: trimmedBase }
  report.id = `A-${Math.max(...reports.map((r) => +r.id.slice(2))) + 1}`
  reports.unshift(report)
  return mock(report)
}

export function pollAnalysisStatus(
  id,
  {
    intervalMs = ANALYSIS_POLL_INTERVAL_MS,
    maxConsecutiveErrors = MAX_CONSECUTIVE_POLL_ERRORS,
    immediate = false,
    onUpdate,
    onComplete,
    onFailed,
    onError,
  } = {},
) {
  let stopped = false
  let timerId = null
  let consecutiveErrors = 0

  const cancel = () => {
    stopped = true
    if (timerId !== null) {
      clearTimeout(timerId)
      timerId = null
    }
  }

  const scheduleNext = () => {
    if (!stopped) {
      timerId = setTimeout(tick, intervalMs)
    }
  }

  const tick = async () => {
    timerId = null
    if (stopped) return
    try {
      const latest = await getAnalysis(id)
      if (stopped) return
      consecutiveErrors = 0
      onUpdate?.(latest)

      const state = latest?.backendStatus ?? latest?.status
      if (state === 'COMPLETED') {
        cancel()
        onComplete?.(latest)
        return
      }
      if (state === 'FAILED') {
        cancel()
        onFailed?.(latest)
        return
      }
      if (state === 'PENDING' || state === 'RUNNING') {
        scheduleNext()
        return
      }
      cancel()
      onError?.(
        new Error(`Unexpected analysis status: ${state ?? 'unknown'}.`),
        { stopped: true, attempts: consecutiveErrors },
      )
    } catch (error) {
      if (stopped) return
      consecutiveErrors += 1
      const giveUp = consecutiveErrors >= maxConsecutiveErrors
      if (giveUp) cancel()
      onError?.(error, { stopped: giveUp, attempts: consecutiveErrors })
      if (!giveUp) scheduleNext()
    }
  }

  if (immediate) tick()
  else scheduleNext()

  return cancel
}

export const getHealth = () => (baseURL
  ? data(http.get('/health'))
  : mock({ backend: 'Mock mode', database: 'Not connected', ai: 'Not configured' }))
