export const KEY = 'impactest-settings'
const defaults = { explain: true, gitUser: '', defaultBranch: 'main' }

export function readSettings() {
  try { return { ...defaults, ...JSON.parse(localStorage.getItem(KEY)) } } catch { return defaults }
}
