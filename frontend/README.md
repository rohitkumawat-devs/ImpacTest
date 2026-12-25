# ImpacTest Frontend

React + Vite + Tailwind CSS v4 dashboard for **ImpacTest — Intelligent Test Impact Analysis Platform**.

## Scripts

```bash
npm install
npm run dev          # http://localhost:5173
npm run build        # production build in dist/
npm run build:single # single self-contained HTML file in dist-single/
npm run lint         # run ESLint
npm run preview      # preview production build locally
```

## Temporary Mock Authentication

> **Warning:** Frontend authentication in `src/services/auth.js` is **temporary mock authentication** for UI development and demos only. It is **not secure** and does **not** replace Spring Boot authentication.

- Accounts and the active session are stored client-side in `sessionStorage` (with an in-memory fallback when storage is blocked) and are cleared when the tab closes or when logging out.
- Do **not** enter real passwords or deploy mock auth as production security.
- OAuth buttons ("Continue with GitHub / Google") are placeholders that redirect to Spring Security's default `/oauth2/authorization/{provider}` endpoint only when `VITE_API_URL` is configured.
- To integrate real backend authentication, replace the implementations of `signup`, `login`, `logout`, and session hydration in `src/services/auth.js` (and update `AuthContext.jsx` as needed) to call the Spring Boot API while preserving `{ name, email }`.

## Mock Data & Simulated Execution

By default (when `VITE_API_URL` is unset), `src/services/api.js` serves client-side mock data from `src/data/mock.js`.

- **Test execution is simulated in mock mode.** The Execution page (`/analyses/:id/execution`) and New Analysis progress timeline do **not** run Maven, JUnit, or the `test-engine` analyzer against a real repository.
- To connect the Spring Boot backend, copy `.env.example` to `.env` and set `VITE_API_URL` (for example `http://localhost:8080/api`).

## Expected REST API (Planned Backend Contract)

See `src/services/api.js` for client calls and `src/data/mock.js` for expected response shapes:

| Method | Path | Body |
| --- | --- | --- |
| `GET` | `/repositories` | — |
| `POST` | `/repositories` | `{ url }` |
| `GET` | `/analyses` | — |
| `GET` | `/analyses/{id}` | — |
| `POST` | `/analyses` | `{ repoId, base, target }` |
| `GET` | `/health` | returns `{ backend, database, ai }` |

`POST /analyses` is currently expected to return the finished report; the progress timeline is animated on the client. For long-running analyses, replace it with polling or server-sent events. Ensure the frontend origin (e.g., `http://localhost:5173`) is allowed in Spring Boot's CORS configuration.
