// Full-screen hand-off between login/signup and the app. It lives outside React,
// so it stays on screen while the page underneath changes, then removes itself.
// Returns how many milliseconds to wait before changing page.
export function playWelcome(name, isNew) {
  if (matchMedia('(prefers-reduced-motion: reduce)').matches) return 0

  const screen = document.createElement('div')
  screen.className = 'welcome'
  screen.setAttribute('role', 'status')
  screen.innerHTML = '<div class="welcome-rings"><i></i><i></i><i></i></div><p class="welcome-title"></p><p class="welcome-text">Opening your workspace</p><div class="welcome-bar"><i></i></div>'
  // textContent, so a typed name is never read as HTML
  screen.querySelector('.welcome-title').textContent = `${isNew ? 'Welcome' : 'Welcome back'}, ${name.split(/\s+/)[0]}`
  document.body.append(screen)
  setTimeout(() => screen.remove(), 2000)
  return 1300
}
