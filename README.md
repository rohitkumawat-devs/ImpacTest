# ImpacTest — Intelligent Test Impact Analysis Platform

> *See the impact. Run the right tests.*

ImpacTest is a full-stack **Test Impact Analysis (TIA)** platform for Java/Maven repositories. Given two Git references (`base` and `target`), it deterministically analyzes source-code changes and class-level dependencies, selects and prioritizes affected JUnit test classes, optionally executes **only the selected Maven tests** inside a hardened offline Docker container, visualizes verified dependency edges in an interactive React Flow graph, and provides **on-demand, read-only** AI explanations via Google Gemini (Spring AI).

Repository: [github.com/rohitkumawat-devs/ImpacTest](https://github.com/rohitkumawat-devs/ImpacTest)

---

## Table of Contents

1. [Project Overview](#1-project-overview)
2. [Problem Statement](#2-problem-statement)
3. [Solution](#3-solution)
4. [Key Features](#4-key-features)
5. [Architecture Diagram](#5-architecture-diagram)
6. [Complete Workflow Diagram](#6-complete-workflow-diagram)
7. [Technology Stack](#7-technology-stack)
8. [How the Test Impact Analysis Algorithm Works](#8-how-the-test-impact-analysis-algorithm-works)
9. [Docker Sandbox Execution & Security](#9-docker-sandbox-execution--security)
10. [Gemini AI Integration & Responsibility Boundaries](#10-gemini-ai-integration--responsibility-boundaries)
11. [Project Folder Structure](#11-project-folder-structure)
12. [Prerequisites](#12-prerequisites)
13. [Installation & Setup](#13-installation--setup)
14. [Environment Variable Configuration](#14-environment-variable-configuration)
15. [Database Configuration](#15-database-configuration)
16. [Starting Required Services](#16-starting-required-services)
17. [Step-by-Step Usage Guide](#17-step-by-step-usage-guide)
18. [API Documentation](#18-api-documentation)
19. [Testing Instructions](#19-testing-instructions)
20. [Sample Analysis Scenarios](#20-sample-analysis-scenarios)
21. [Screenshots](#21-screenshots)
22. [Current Limitations & Future Improvements](#22-current-limitations--future-improvements)
23. [Contribution Guidelines](#23-contribution-guidelines)
24. [License](#24-license)
25. [Author](#25-author)

---

## 1. Project Overview

ImpacTest is organized as a modular monorepo with strict separation of responsibilities:

- **`test-engine/`** — Standalone, deterministic Java CLI (`test-engine.jar`) responsible for Git diff detection, Java AST parsing, dependency graph construction, reverse BFS impact propagation, conservative fallback handling, and test prioritization.
- **`backend/`** — Spring Boot `4.2.1` REST API orchestrating JWT authentication, repository registration, asynchronous analysis execution outside database transactions, PostgreSQL persistence, optional hardened Docker sandbox execution, XXE-safe Surefire XML parsing, and optional on-demand Gemini explanations.
- **`frontend/`** — React `19` + Vite `8` + Tailwind CSS `4` dashboard featuring interactive dependency graphs (`@xyflow/react`), live status polling, analysis history, execution results, and an opt-in AI explanation panel.
- **`infrastructure/sandbox/`** — Pinned Docker image (`maven:3.9.16-eclipse-temurin-25-alpine`) and strict POSIX `/bin/sh` runner script for isolated, offline Maven test execution.

### Core Design Principles

- **Deterministic test selection:** Only `test-engine` decides which tests to select, using Git diffs and static dependency analysis. AI never selects, skips, or executes tests.
- **Safety first (fail-closed defaults):** Both test execution (`impactest.analysis.execute-tests`) and Docker sandboxing (`impactest.sandbox.enabled`), as well as Gemini explanations (`impactest.ai.enabled`), default to `false`.
- **Untrusted code isolation:** Repository cloning, engine execution, and Docker runs never hold a database transaction open, and untrusted Maven builds never fall back to host execution.
- **Explainable, honest UI:** Live views display only verified backend data — no fabricated dependency edges, no fake execution metrics, and clear empty/legacy states when data is unavailable.

---

## 2. Problem Statement

As Java repositories grow, running the entire test suite after every commit or pull request creates avoidable engineering friction:

- **Slow feedback loops:** Developers wait for unrelated test classes to compile and run even when a change touches only a single module or class.
- **Wasted compute:** CI pipelines repeatedly execute unaffected tests across large multi-module repositories.
- **Opaque failures and regressions:** When a build breaks or a broad suite is triggered, engineers often lack a quick visual picture of *why* a given test was impacted by a change.
- **Security risk in automated execution:** Running tests from arbitrary public repositories directly on a backend host exposes credentials, databases, and the local filesystem.

---

## 3. Solution

ImpacTest addresses these problems through a four-stage pipeline:

1. **Detect & analyze deterministically:** Compare two Git refs (`base` and `target`), parse Java sources at the target commit using JavaParser (configured for `JAVA_25`), and build a module-scoped directed dependency graph with JGraphT.
2. **Select & fall back safely:** Run reverse BFS from changed classes to find impacted classes and affected JUnit test classes, assigning priority (`HIGH`, `MEDIUM`, `LOW`) by dependency distance. Whenever static analysis is incomplete (e.g., build/resource/config changes, parse errors, compact source test files, module imports, or unmapped classes), ImpacTest triggers a **conservative fallback** and selects all tests rather than silently missing regressions.
3. **Execute selectively inside a sandbox:** When explicitly enabled via dual feature flags, export the exact target commit (with `.git/` stripped) and execute only selected Maven test classes inside an offline, resource-capped, non-root Docker container using a pre-warmed read-only Maven cache.
4. **Visualize & explain:** Persist structured results and verified impacted-subgraph edges in PostgreSQL, render them with React Flow, and optionally generate read-only natural-language explanations via Google Gemini on user request.

---

## 4. Key Features

- **JWT-authenticated REST API** with stateless sessions, BCrypt password hashing, and per-user repository/analysis ownership checks.
- **Public GitHub repository management** enforcing HTTPS `github.com/<owner>/<repo>` URL validation and full branch/tag fetching into detached isolated workspaces.
- **Non-blocking asynchronous analysis lifecycle** (`PENDING` → `RUNNING` → `COMPLETED` / `FAILED`) with post-commit dispatch so Git clone, engine execution, and Docker never hold open database transactions.
- **Module-aware dependency analysis** using `<moduleRoot>:<fqn>` identity keys (plain `<fqn>` at repo root) so subprojects with identical FQNs never collide.
- **Real dependency graph visualization** distinguishing:
  - Actual source-code dependencies (`IMPORT`, `REFERENCE`, `SUPERTYPE`) — solid arrows
  - Synthetic impact propagation (`SUBTYPE_PROPAGATION`, `IMPL_CONVENTION`) — dashed arrows
  - Historical change links (`REMOVED_OR_RENAMED`) — dotted arrows
  - Deterministic BFS-distance layered layout, curved separation for bidirectional edges, and an interactive node inspector panel.
- **Hardened offline Docker test execution** with dual feature flags, strict FQN/path allowlists, bounded output capture, container cleanup (`docker rm -f`), mixed-build classification (Maven executed; non-Maven modules reported honestly as unsupported with warnings), and XXE-safe Surefire XML parsing.
- **On-demand Gemini AI explanations** powered by Spring AI `2.1.1` (`gemini-3.1-flash-lite` default, `thinking-level=LOW`, single attempt with retries disabled), strictly read-only with untrusted-data prompt framing and secret redaction in logs.
- **Windows-safe workspace cleanup** that clears read-only `.git` object attributes before deleting temporary analysis directories in `finally`.

---

## 5. Architecture Diagram

```mermaid
flowchart LR
    User["Developer Browser"] --> Frontend["React 19 + Vite Frontend (Port 5173)"]
    Frontend -->|"/api proxy (JWT Bearer)"| Backend["Spring Boot 4.2.1 Backend (Port 8080)"]

    Backend -->|"JPA / Hibernate"| DB[("PostgreSQL (Port 5433)")]
    Backend -->|"git clone / export commit"| Workspaces["Temp Workspaces (../workspaces)"]
    Backend -->|"ProcessBuilder (--input / --output JSON)"| Engine["test-engine.jar (Deterministic TIA)"]
    Engine -->|"Reads cloned repo"| Workspaces

    Backend -.->|"Optional (Dual Flag ON)"| Sandbox["Docker Sandbox (Offline, Non-Root)"]
    Sandbox -.->|"Mounts /workspace (no .git)"| Workspaces
    Sandbox -.->|"Mounts /m2-cache (readonly)"| M2Cache["Pre-warmed Maven Cache"]

    Backend -.->|"Optional (On-Demand POST)"| Gemini["Google Gemini Developer API (Spring AI 2.1.1)"]
```

---

## 6. Complete Workflow Diagram

```mermaid
sequenceDiagram
    actor Dev as Developer
    participant UI as React Frontend
    participant API as Spring Boot Backend
    participant DB as PostgreSQL
    participant WS as Git Workspace
    participant Eng as test-engine.jar
    participant Dkr as Docker Sandbox
    participant AI as Gemini API

    Dev->>UI: Select repo, enter base and target refs
    UI->>API: POST /api/analyses (JWT)
    API->>DB: Save analysis as PENDING
    API-->>UI: 201 Created (analysis ID)

    Note over API,DB: After transaction commit (async executor, no DB tx held)
    API->>DB: Transition PENDING -> RUNNING
    API->>WS: Clone GitHub repo & fetch branches/tags
    API->>Eng: Execute CLI (executeTests=false)
    Eng-->>API: Response JSON (changes, edges, impacted classes, selected tests, warnings)

    opt execute-tests=true AND sandbox.enabled=true AND selectedTests non-empty
        API->>WS: Export exact targetRef commit & strip .git/
        API->>Dkr: Run only selected Maven test classes (--network=none)
        Dkr-->>API: Exit code + Surefire XML reports
        API->>API: XXE-safe XML parse + merge results & warnings
        API->>Dkr: Force-remove container (finally)
    end

    API->>DB: Save COMPLETED (summary + result_json)
    API->>WS: Delete analysis workspaces (finally)

    loop Every 2s while PENDING/RUNNING
        UI->>API: GET /api/analyses/{id}
        API-->>UI: Current status / full results
    end

    UI->>Dev: Render stats, dependency graph, selected tests, execution results

    opt User clicks "Explain with AI"
        Dev->>UI: Click Explain with AI
        UI->>API: POST /api/analyses/{id}/explanation
        API->>DB: Read stored analysis (ownership verified)
        API->>AI: Send bounded untrusted-data metadata JSON
        AI-->>API: Structured JSON (why, changed, impact, failure)
        API-->>UI: AnalysisExplanationResponse
    end
```

---

## 7. Technology Stack

| Category | Technologies (Verified from Repo) |
| --- | --- |
| **Frontend** | React `19.3.1`, Vite `8.4.5`, React Router `7.18.8`, Tailwind CSS `4.3.5`, `@xyflow/react` `13.1.0`, Axios `1.23.0`, Recharts `3.11.3`, ESLint `10.17.0` |
| **Backend** | Java `25`, Spring Boot `4.2.1` (WebMVC, Data JPA, Security, Validation), Maven, Lombok, JJWT `0.12.6`, Jackson 3 (`tools.jackson`), H2 (test scope) |
| **Test Engine** | Java (compiled with `--release 21`), JavaParser `3.29.0` (`LanguageLevel.JAVA_25`), Eclipse JGit `6.10.0.202406032230-r`, JGraphT `1.5.2`, Jackson Databind `2.18.2`, SLF4J `2.0.16`, JUnit Jupiter `5.11.3`, Maven Shade Plugin `3.6.0` |
| **Database** | PostgreSQL (`localhost:5433/impactest_db`) |
| **AI Integration** | Spring AI `2.1.1` (`spring-ai-bom`, `spring-ai-starter-model-google-genai`), Google GenAI Java SDK `2.7.0`, Google Gemini Developer API (default configurable model: `gemini-3.1-flash-lite`) |
| **Infrastructure** | Docker (`maven:3.9.16-eclipse-temurin-25-alpine`, digest-pinned), POSIX `/bin/sh` runner, offline read-only Maven dependency cache |

---

## 8. How the Test Impact Analysis Algorithm Works

The analysis pipeline is implemented in `test-engine/src/main/java/com/impactest/engine/`:

1. **Git Diff Detection (`GitChangeDetector`):**
   - Uses Eclipse JGit to diff `baseRef` vs. `targetRef` with `RenameDetector`.
   - Classifies every changed file as `ADDED`, `MODIFIED`, `DELETED`, or `RENAMED` (recording `oldFilePath` for renames).
   - Creates an isolated temporary clone at `targetRef` so the input repository is never mutated.

2. **Java Source Parsing (`JavaSourceAnalyzer`):**
   - Parses Java files using JavaParser `3.29.0` configured with `LanguageLevel.JAVA_25`.
   - Extracts module-scoped class metadata (`JavaClassInfo`): `fullName`, `simpleName`, `filePath`, `testClass`, `imports`, `referencedTypes`, and `superTypes`.
   - Records parse errors and unsupported/ambiguous Java construct limitations (such as Java 25 compact source files containing test methods and module imports) instead of silently ignoring them.

3. **Dependency Graph Construction (`DependencyGraphBuilder`):**
   - Builds a directed JGraphT graph (`DefaultDirectedGraph<String, DefaultEdge>`) where **`source -> target` means `source` depends on `target`**.
   - Preserves module boundaries using `identityKey = <moduleRoot>:<fqn>` (plain `<fqn>` for root-level single-module repos).
   - Uses a single shared builder (`buildGraphWithMetadata(...)`, with `buildGraph(...)` delegating to it) that assigns deterministic relationship precedence when multiple rules hit the same `(source, target)` pair:

   | Relationship Type | Precedence | Category | Meaning |
   | --- | :---: | --- | --- |
   | `SUPERTYPE` | 6 | Actual dependency | Class/interface extends or implements target |
   | `IMPORT` | 5 | Actual dependency | Explicit non-wildcard import |
   | `REFERENCE` | 4 | Actual dependency | Type reference resolved within the same module |
   | `SUBTYPE_PROPAGATION` | 3 | Synthetic propagation | Reverse edge (`super -> sub`) for polymorphic impact propagation |
   | `IMPL_CONVENTION` | 2 | Synthetic propagation | Reverse edge (`Interface -> *Impl`) naming-convention link |
   | `REMOVED_OR_RENAMED` | 1 | Historical / change | Reference from existing class to a deleted/renamed class |

   - Exports only edges within the impacted subgraph, sorted deterministically by `(source, target)`, capped at **`500` edges** (`ImpactAnalysisOrchestrator.MAX_DEPENDENCY_EDGES`) with a warning emitted on truncation.

4. **Reverse BFS Traversal (`DependencyGraphBuilder.findImpactedClasses`):**
   - Seeds a queue with changed class identities at distance `0`.
   - Traverses `graph.incomingEdgesOf(current)` (if `X -> current`, `X` depends on `current`, so `X` is impacted at `distance + 1`).
   - Records the shortest dependency distance to every reachable class.

5. **Impacted Test Selection & Conservative Fallback (`ImpactAnalysisOrchestrator` & `TestImpactSelector`):**
   - Selects test classes that are:
     1. Added by conservative fallback, or
     2. Directly reachable in the impacted dependency graph, or
     3. Matched by naming convention (`FooTest`, `FooTests`, `TestFoo`) strictly within the **same module and package** as an impacted production class.
   - Deduplicates strictly by module-scoped `identityKey` (so `mod-a:com.example.AppTest` and `mod-b:com.example.AppTest` remain distinct).
   - **Conservative fallback** selects all discovered tests whenever diffs exist and any of the following occur:
     - Build/resource/configuration file changed (e.g., `pom.xml`, `build.gradle(.kts)`, `settings.gradle(.kts)`, `gradle.properties`, `MODULE.bazel`, `.bazelversion`, `mvnw`/`gradlew`, `.mvn/`, `src/main/resources/`, `src/test/resources/`, `src/main/webapp/`, `META-INF/`, `config/`, or `.properties`/`.yml`/`.yaml`/`.xml`/`.sql`/`.conf`/`.cfg`/`.ini`/`.toml`/`.env`)
     - Any Java file failed to parse
     - Analysis encountered unsupported/ambiguous Java constructs
     - A changed/deleted/renamed Java file could not be mapped to a parsed class or vertex

6. **Test Prioritization (`TestImpactSelector`):**

   | Condition | Priority | Reason |
   | --- | --- | --- |
   | Conservative fallback | `HIGH` | `Fallback: <specific reason(s)>` |
   | `distance == 0` | `HIGH` | `Test class was directly modified` |
   | `distance == 1` | `HIGH` | `Directly depends on a changed class` |
   | `distance == 2` | `MEDIUM` | `Indirectly impacted (dependency distance: 2)` |
   | `distance >= 3` | `LOW` | `Indirectly impacted (dependency distance: N)` |

   Output is sorted deterministically by `(dependencyDistance, testClass)`.

---

## 9. Docker Sandbox Execution & Security

Backend-orchestrated execution lives in `DockerSandboxExecutor.java`, `SandboxExecutionProperties.java`, `SurefireReportParser.java`, `BoundedOutputCollector.java`, and `infrastructure/sandbox/`.

### Double-Flag Fail-Closed Gate
- The backend **always** passes `executeTests=false` to `test-engine.jar`, so untrusted tests never execute on the host JVM.
- Container execution requires **both** `impactest.analysis.execute-tests=true` **and** `impactest.sandbox.enabled=true`, plus an explicit `impactest.sandbox.maven-cache-path`.
- If Docker is unavailable, the image is missing, or the cache is unconfigured, execution fails closed with `Status.ERROR` — **never** falling back to host Maven.

### Container Runtime Controls
Every `docker run` invocation constructed via `ProcessBuilder` argument lists enforces:

| Control | Flag / Setting | Purpose |
| --- | --- | --- |
| No network | `--network=none` | Blocks internet, host PostgreSQL (`5433`), LAN, and metadata services |
| CPU limit | `--cpus=1.0` | Caps CPU usage (configurable) |
| Memory limit | `--memory=1024m --memory-swap=1024m` | Caps RAM with swap disabled; `MAVEN_OPTS` sets `-Xmx512m` |
| Process limit | `--pids-limit=256` | Mitigates fork bombs |
| Non-root user | `--user=1000:1000` | Runs as unprivileged `sandbox` user |
| Dropped capabilities | `--cap-drop=ALL` | Removes Linux kernel capabilities |
| Privilege lock | `--security-opt=no-new-privileges:true` | Prevents setuid/capability escalation |
| Immutable root FS | `--read-only` | Prevents modifying container filesystem |
| Bounded scratch | `--tmpfs /tmp:rw,noexec,nosuid,size=256m` | Caps temp disk and blocks native binary execution in `/tmp` |
| Open file cap | `--ulimit nofile=1024:1024` | Limits file descriptors |
| Offline Maven cache | `--mount type=bind,source=<cache>,target=/m2-cache,readonly` | Read-only pre-warmed cache; host `~/.m2` is never mounted |
| Clean target source | `exportCommitWorkspace(...)` | Exact `targetRef` commit checked out with `.git/` stripped |
| No host secrets | Explicit env allowlist | No Docker socket, no DB passwords, no JWT secrets, no API keys |
| Cleanup & timeouts | `docker rm -f` in `finally` | Removes container on success, failure, timeout, or interruption |

### Input Validation, Mixed-Build Handling & Report Parsing
- `DockerSandboxExecutor` and `run-tests.sh` both strictly validate test FQNs (`^[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)*$`), reject traversal/dot/symlink paths and symlinked `pom.xml`, reject mount paths containing commas/newlines, and avoid `eval`/shell string interpolation.
- **Mixed-build repositories:** Each selected module is classified independently. Modules with a regular `pom.xml` run in Docker; valid non-Maven modules (Gradle, Ant, Bazel, SBT, or unrecognized) are never passed to Maven, receive explicit `Status.ERROR` messages noting the detected build system, and emit per-module warnings so they are never silently reported as `Passed`.
- **Surefire XML parsing (`SurefireReportParser`):** Parses reports with XXE defenses enabled, enforces per-file (`2 MB`) and total (`16 MB`) size limits, handles missing/malformed/oversized XML as `ERROR`, and overrides passing XML whenever Docker exits non-zero.
- **Bounded output capture (`BoundedOutputCollector`):** Bounds stdout/stderr while streaming (head + tail bytes) rather than buffering unbounded logs in memory.

See [infrastructure/sandbox/README.md](infrastructure/sandbox/README.md) for image-building details and security caveats.

---

## 10. Gemini AI Integration & Responsibility Boundaries

AI explanation support lives in `AiExplanationProperties.java`, `AnalysisExplanationPromptBuilder.java`, `AnalysisExplanationService.java`, `AnalysisExplanationResponse.java`, and `AnalysisExplanationController.java`.

### Strict Responsibility Boundaries
- **Deterministic engine selects; AI only explains.** `AnalysisExplanationService` has **no** dependency on `EngineExecutionService`, `DockerSandboxExecutor`, `AnalysisExecutionCoordinator`, `AnalysisStateService`, or JPA write repositories.
- **No Spring AI tool/function calling (`@Tool`)** is registered.
- **On-demand only:** Explanations are generated only when the user clicks **Explain with AI** (`POST /api/analyses/{id}/explanation`), never automatically during analysis creation, execution, or `GET /api/analyses/{id}` polling.
- **Disabled by default:** `impactest.ai.enabled=false` and `spring.ai.model.chat=none` prevent startup failures and external calls when no API key is configured.

### Safety, Free-Tier Controls & Prompt-Injection Defense
- **Untrusted-data framing:** All repository-derived fields (`filePath`, class names, selection reasons, warnings, Surefire error messages) are placed inside `<untrusted_analysis_data>...</untrusted_analysis_data>` with embedded delimiter tags neutralized and ASCII control characters stripped.
- **Bounded metadata only:** Prompts never contain source code, credentials, API keys, or raw build logs. Progressive truncation strictly enforces `impactest.ai.max-prompt-chars` (default `12000`).
- **Free-tier friendly defaults:** `spring.ai.retry.max-attempts=1` (disables Spring AI's default 10-attempt retry loop), `spring.ai.google.genai.chat.thinking-level=LOW`, and `spring.ai.google.genai.chat.max-output-tokens=1024`.
- **Sanitized observability:** Logs elapsed time (`ms`), model name, exception class, HTTP status code (when available), and redacted error detail (`GEMINI_API_KEY`, `AIza...`, `key=...`, and `Bearer ...` stripped). API keys and prompt bodies are never logged.
- **Privacy note:** If using Google AI Studio's free tier, avoid submitting private or proprietary repository metadata, as Google's free-tier terms may allow prompts/responses to be used to improve its models. Use a project with no billing account attached if strict zero-cost enforcement is required.

---

## 11. Project Folder Structure

```text
ImpacTest/
├── frontend/                              # React 19 + Vite + Tailwind CSS dashboard
│   ├── vite.config.js                     # Dev server (port 5173) & /api -> localhost:8080 proxy
│   ├── package.json
│   └── src/
│       ├── main.jsx                       # Router configuration & AuthProvider
│       ├── index.css                      # Theme tokens & React Flow control styles
│       ├── context/AuthContext.jsx        # Session restore, JWT expiry check, logout
│       ├── services/
│       │   ├── api.js                     # Axios client, interceptors, response adapters, polling
│       │   ├── auth.js                    # Auth calls & sessionStorage handling
│       │   └── settings.js                # Local preferences (AI toggle, defaults)
│       ├── components/
│       │   ├── AuthForm.jsx               # Login/signup form
│       │   ├── Graph.jsx                  # React Flow dependency graph & node inspector
│       │   ├── Layout.jsx                 # App shell & navigation
│       │   ├── Logo.jsx
│       │   ├── ProtectedRoute.jsx
│       │   └── ui.jsx                     # Shared Panel, Stats, Status, Table, Load, Empty
│       ├── pages/
│       │   ├── Landing.jsx                # /
│       │   ├── Login.jsx                  # /login
│       │   ├── Signup.jsx                 # /signup
│       │   ├── Dashboard.jsx              # /dashboard
│       │   ├── Repositories.jsx           # /repositories
│       │   ├── NewAnalysis.jsx            # /new-analysis
│       │   ├── Results.jsx                # /analyses/:id (graph, AI panel, tables)
│       │   ├── Execution.jsx              # /analyses/:id/execution
│       │   ├── History.jsx                # /history
│       │   └── Settings.jsx               # /settings
│       └── data/mock.js                   # Fallback mock dataset when VITE_API_URL is unset
│
├── backend/                               # Spring Boot 4.2.1 REST API (Java 25, Maven)
│   ├── pom.xml
│   └── src/
│       ├── main/
│       │   ├── java/com/impactest/backend/
│       │   │   ├── BackendApplication.java
│       │   │   ├── config/                # SecurityConfig, AnalysisExecutorConfig, properties
│       │   │   ├── controller/            # Auth, Health, Test, Repository, Analysis, Explanation
│       │   │   ├── dto/                   # Request & response DTOs
│       │   │   ├── engine/                # Engine request/response DTOs & exception
│       │   │   ├── entity/                # User, Repository, Analysis, AnalysisResult, AnalysisStatus
│       │   │   ├── repository/            # Spring Data JPA repositories
│       │   │   ├── security/              # JwtAuthenticationFilter, JwtService
│       │   │   └── service/               # Workspace, Engine, Coordinator, State, Docker, AI, Surefire
│       │   └── resources/application.properties
│       └── test/
│           ├── java/com/impactest/backend/
│           │   ├── BackendApplicationTests.java
│           │   └── service/               # Unit & offline integration tests (H2)
│           └── resources/application.properties
│
├── test-engine/                           # Standalone deterministic TIA engine
│   ├── pom.xml                            # Maven Shade Plugin -> target/test-engine.jar
│   └── src/
│       ├── main/java/com/impactest/engine/
│       │   ├── EngineApplication.java     # CLI (--input <req.json> --output <res.json>)
│       │   ├── git/GitChangeDetector.java
│       │   ├── analysis/JavaSourceAnalyzer.java
│       │   ├── dependency/DependencyGraphBuilder.java
│       │   ├── selection/TestImpactSelector.java
│       │   ├── execution/MavenTestExecutor.java
│       │   ├── service/ImpactAnalysisOrchestrator.java
│       │   └── model/                     # Request, Response, DependencyEdge, JavaClassInfo, etc.
│       └── test/java/com/impactest/engine/
│
├── infrastructure/
│   └── sandbox/
│       ├── Dockerfile                     # Pinned Maven 3.9.16 + Temurin JDK 25 Alpine
│       ├── run-tests.sh                   # Strict POSIX runner for selected Maven tests
│       └── README.md                      # Sandbox build, cache & security notes
│
├── docs/                                  # Reserved for shared documentation
├── workspaces/                            # Runtime temp clones & exported commits (gitignored)
└── README.md
```

---

## 12. Prerequisites

- **JDK 25** (required by `backend/pom.xml`; also satisfies `test-engine`'s `--release 21` build)
- **Apache Maven 3.9+**
- **Node.js 20+ and npm** (for Vite 8 / React 19 frontend)
- **PostgreSQL** (configured at `localhost:5433`, database `impactest_db`)
- **Git** (used on `PATH` by `RepositoryWorkspaceService` for cloning and commit export)
- **Docker Desktop / Docker Engine** *(optional — required only when enabling sandboxed test execution)*
- **Google AI Studio API key** *(optional — required only when enabling on-demand Gemini explanations)*

---

## 13. Installation & Setup

### 1. Clone the repository

```powershell
git clone https://github.com/rohitkumawat-devs/ImpacTest.git
cd ImpacTest
```

### 2. Build the core `test-engine` fat JAR

The backend executes `test-engine/target/test-engine.jar` directly, so build it before running analyses:

```powershell
Set-Location test-engine
mvn clean package
Set-Location ..
```

### 3. Install frontend dependencies & configure API proxy

```powershell
Set-Location frontend
npm install
Set-Content -Path .env.local -Value "VITE_API_URL=/api"
Set-Location ..
```

> **Note:** `frontend/.env.local` routes requests through Vite's dev proxy (`/api` → `http://localhost:8080`, configured in `frontend/vite.config.js`). Ensure `.env.local` stays gitignored. Without `VITE_API_URL`, the frontend serves mock data from `src/data/mock.js`.

### 4. *(Optional)* Build the Docker sandbox image & prepare an offline Maven cache

```powershell
docker build -t impactest-sandbox:3.9.16-jdk25 infrastructure/sandbox
```

Create a dedicated directory **outside** the repository and your personal `~/.m2/repository` to hold pre-warmed Maven dependencies (for example, `C:\path\to\impactest-sandbox-m2`). Warm it only from trusted projects before enabling offline execution. Do **not** mount your host `~/.m2/repository` into untrusted containers.

---

## 14. Environment Variable Configuration

All sensitive credentials and optional feature flags are read from environment variables in `backend/src/main/resources/application.properties`. Never hardcode or commit real values.

| Variable | Required? | Default | Purpose |
| --- | --- | --- | --- |
| `DB_PASSWORD` | **Yes** | *(none)* | PostgreSQL password for user `postgres` |
| `JWT_SECRET` | **Yes** | *(none)* | Signing secret for JWT tokens (use a strong Base64/random secret) |
| `IMPACTEST_WORKSPACE_ROOT` | No | `../workspaces` | Root directory for temporary analysis workspaces |
| `IMPACTEST_ENGINE_JAR_PATH` | No | `../test-engine/target/test-engine.jar` | Path to packaged `test-engine` JAR |
| `IMPACTEST_ENGINE_TIMEOUT_BUFFER_SECONDS` | No | `60` | Extra buffer beyond analysis timeout for engine subprocess |
| `IMPACTEST_ANALYSIS_EXECUTE_TESTS` | No | `false` | First gate for running selected tests |
| `IMPACTEST_ANALYSIS_TIMEOUT_SECONDS` | No | `300` | Analysis and execution timeout budget |
| `IMPACTEST_ANALYSIS_CORE_POOL_SIZE` | No | `2` | Async analysis executor core threads |
| `IMPACTEST_ANALYSIS_MAX_POOL_SIZE` | No | `2` | Async analysis executor max threads |
| `IMPACTEST_ANALYSIS_QUEUE_CAPACITY` | No | `20` | Async analysis executor queue capacity |
| `IMPACTEST_SANDBOX_ENABLED` | No | `false` | Second gate enabling Docker sandbox execution |
| `IMPACTEST_SANDBOX_DOCKER_BIN` | No | `docker` | Docker CLI executable |
| `IMPACTEST_SANDBOX_IMAGE` | No | `impactest-sandbox:3.9.16-jdk25` | Pinned sandbox container image |
| `IMPACTEST_SANDBOX_CPUS` | No | `1.0` | Container CPU quota |
| `IMPACTEST_SANDBOX_MEMORY` | No | `1024m` | Container memory limit |
| `IMPACTEST_SANDBOX_MEMORY_SWAP` | No | `1024m` | Container memory + swap limit |
| `IMPACTEST_SANDBOX_PIDS_LIMIT` | No | `256` | Max container PIDs |
| `IMPACTEST_SANDBOX_USER` | No | `1000:1000` | Non-root container UID:GID |
| `IMPACTEST_SANDBOX_TMPFS_SIZE` | No | `256m` | Size cap for `/tmp` tmpfs |
| `IMPACTEST_SANDBOX_ULIMIT_NOFILE` | No | `1024:1024` | Open file descriptor limit |
| `IMPACTEST_SANDBOX_MAVEN_CACHE_PATH` | When sandbox ON | `""` (blank) | Absolute path to read-only pre-warmed offline Maven cache |
| `IMPACTEST_SANDBOX_TIMEOUT_SECONDS` | No | `300` | Max sandbox runtime per analysis |
| `IMPACTEST_AI_ENABLED` | No | `false` | Enables `POST /api/analyses/{id}/explanation` |
| `IMPACTEST_AI_CHAT_PROVIDER` | When AI ON | `none` | Set to `google-genai` when enabling Gemini |
| `GEMINI_API_KEY` | When AI ON | `""` (blank) | Google AI Studio API key |
| `IMPACTEST_AI_MODEL` | No | `gemini-3.1-flash-lite` | Gemini model ID (confirm free-tier eligibility in AI Studio) |
| `IMPACTEST_AI_TEMPERATURE` | No | `0.2` | Sampling temperature (ignored by models that disallow custom sampling) |
| `IMPACTEST_AI_MAX_PROMPT_CHARS` | No | `12000` | Hard cap on serialized user prompt length |
| `IMPACTEST_AI_TIMEOUT_SECONDS` | No | `30` | Backend timeout for Gemini explanation requests |
| `VITE_API_URL` *(frontend)* | No | *(unset → mock mode)* | Set to `/api` in `frontend/.env.local` for live backend |

Additional fixed Spring AI settings in `backend/src/main/resources/application.properties`:
- `spring.ai.retry.max-attempts=1`
- `spring.ai.google.genai.chat.thinking-level=LOW`
- `spring.ai.google.genai.chat.max-output-tokens=1024`

---

## 15. Database Configuration

ImpacTest uses PostgreSQL with Hibernate `ddl-auto=update`:

```properties
spring.datasource.url=jdbc:postgresql://localhost:5433/impactest_db
spring.datasource.username=postgres
spring.datasource.password=${DB_PASSWORD}
spring.jpa.hibernate.ddl-auto=update
```

Create the database before starting the backend (if it does not exist yet):

```sql
CREATE DATABASE impactest_db;
```

### Schema Overview (from JPA Entities)

| Table | Entity | Key Columns |
| --- | --- | --- |
| `users` | `User` | `id`, `name`, `email` (unique), `password` (BCrypt hash), `created_at` |
| `repositories` | `Repository` | `id`, `name`, `url`, `default_branch`, `user_id` (FK → `users`), `created_at` |
| `analyses` | `Analysis` | `id`, `repository_id` (FK → `repositories`), `base_branch`, `target_branch`, `status` (`PENDING`/`RUNNING`/`COMPLETED`/`FAILED`), `created_at`, `started_at`, `completed_at`, `error_message` (`TEXT`), `total_test_classes`, `selected_test_count`, `skipped_test_count`, `passed_tests`, `failed_tests`, `execution_time_ms` |
| `analysis_results` | `AnalysisResult` | `analysis_id` (PK/FK → `analyses`), `result_json` (`TEXT` serialized engine response including `dependencyEdges`), `created_at` |

*(Backend automated tests use an isolated in-memory H2 database configured in `backend/src/test/resources/application.properties` and do not require PostgreSQL.)*

---

## 16. Starting Required Services

### Terminal 1 — Start Spring Boot Backend (`http://localhost:8080`)

Ensure PostgreSQL is running on port `5433`, then run (PowerShell):

```powershell
Set-Location backend

# Required
$env:DB_PASSWORD = "<your-postgres-password>"
$env:JWT_SECRET  = "<your-jwt-secret>"

# Optional: enable isolated offline Docker test execution (requires Docker + pre-warmed cache)
# $env:IMPACTEST_ANALYSIS_EXECUTE_TESTS = "true"
# $env:IMPACTEST_SANDBOX_ENABLED = "true"
# $env:IMPACTEST_SANDBOX_MAVEN_CACHE_PATH = "C:\path\to\impactest-sandbox-m2"

# Optional: enable on-demand Gemini explanations (requires Google AI Studio key)
# $env:IMPACTEST_AI_ENABLED = "true"
# $env:IMPACTEST_AI_CHAT_PROVIDER = "google-genai"
# $env:IMPACTEST_AI_MODEL = "gemini-3.1-flash-lite"
# $env:GEMINI_API_KEY = "<your-google-ai-studio-api-key>"

mvn spring-boot:run
```

> **PowerShell tip:** Use single quotes (`'...'`) if a password or secret contains `$` characters.

### Terminal 2 — Start React Frontend (`http://localhost:5173`)

```powershell
Set-Location frontend
npm run dev
```

Verify the backend is healthy:

```powershell
Invoke-RestMethod -Uri "http://localhost:8080/api/health"
```

---

## 17. Step-by-Step Usage Guide

1. Open `http://localhost:5173` and click **Sign up** (`/signup`). Creating an account automatically logs you in and stores the JWT in `sessionStorage`.
2. Navigate to **Repositories** (`/repositories`) and connect a public GitHub Maven repository URL (e.g., `https://github.com/jenkins-docs/simple-java-maven-app`).
3. Navigate to **New Analysis** (`/new-analysis`), select the repository, enter valid **Base** and **Target** Git refs (branch, tag, or commit SHA), and submit.
4. ImpacTest polls `GET /api/analyses/{id}` every 2 seconds while status is `PENDING` or `RUNNING`, then navigates automatically to `/analyses/{id}` on completion.
5. On **Results** (`/analyses/{id}`):
   - Review summary metrics (`Files changed`, `Classes affected`, `Tests selected`, `Tests skipped`, `Passed`, `Failed`).
   - Explore the interactive **Dependency graph** — click any node to open the details drawer and inspect real incoming/outgoing edges, selection reasons, and execution status.
   - Review warnings (including conservative fallback triggers or unsupported non-Maven module notices), changed files, impacted classes, and selected tests.
   - *(Optional)* Click **Explain with AI** to request an on-demand Gemini explanation (`why`, `changed`, `impact`, `failure`).
6. Click **Test execution →** (`/analyses/{id}/execution`) to inspect per-class execution counts, durations, statuses, and Surefire failure messages (or an honest `"Tests were not executed"` state when execution flags are disabled).
7. Revisit past runs anytime under **History** (`/history`) and **Dashboard** (`/dashboard`).

---

## 18. API Documentation

All endpoints are served under `/api`. Only `/api/health`, `/api/auth/register`, and `/api/auth/login` are public; all others require `Authorization: Bearer <token>`.

### Endpoint Summary

| Method | Path | Auth | Description |
| --- | --- | :---: | --- |
| `GET` | `/api/health` | Public | Returns `{ status, message }` |
| `POST` | `/api/auth/register` | Public | Registers a new user (`201 Created`) |
| `POST` | `/api/auth/login` | Public | Authenticates and returns JWT (`200 OK`) |
| `GET` | `/api/test/protected` | JWT | Verifies JWT authentication |
| `GET` | `/api/repositories` | JWT | Lists repositories owned by the current user |
| `POST` | `/api/repositories` | JWT | Registers a public GitHub repository (`201 Created`) |
| `DELETE` | `/api/repositories/{id}` | JWT | Deletes a repository owned by the current user |
| `POST` | `/api/analyses` | JWT | Creates an analysis (`PENDING`) and dispatches async execution (`201 Created`) |
| `GET` | `/api/analyses` | JWT | Lists summary records for the current user's analyses |
| `GET` | `/api/analyses/{id}` | JWT | Returns full analysis detail, edges, warnings, and execution results |
| `POST` | `/api/analyses/{id}/explanation` | JWT | Generates an on-demand Gemini explanation (`COMPLETED` / `FAILED` only) |

### Key Request & Response Payloads

**Register — `POST /api/auth/register`**
```json
// Request (password min 8 chars)
{ "name": "Developer", "email": "dev@example.com", "password": "<password>" }

// Response (201)
{ "message": "User registered successfully", "userId": 1, "name": "Developer", "email": "dev@example.com" }
```

**Login — `POST /api/auth/login`**
```json
// Request
{ "email": "dev@example.com", "password": "<password>" }

// Response (200)
{ "message": "...", "token": "<jwt>", "userId": 1, "name": "Developer", "email": "dev@example.com" }
```

**Register Repository — `POST /api/repositories`**
```json
// Request (url must match ^https://github\.com/[^/]+/[^/]+/?$)
{
  "name": "simple-java-maven-app",
  "url": "https://github.com/jenkins-docs/simple-java-maven-app",
  "defaultBranch": "master"
}

// Response (201)
{
  "id": 1,
  "name": "simple-java-maven-app",
  "url": "https://github.com/jenkins-docs/simple-java-maven-app",
  "defaultBranch": "master"
}
```

**Create Analysis — `POST /api/analyses`**
```json
// Request
{ "repoId": 1, "base": "3aa304a", "target": "d77fbf2" }
```

**Analysis Detail — `GET /api/analyses/{id}`**
```json
{
  "id": 18,
  "repoId": 1,
  "repoName": "simple-java-maven-app",
  "base": "3aa304a",
  "target": "d77fbf2",
  "status": "COMPLETED",
  "createdAt": "...",
  "startedAt": "...",
  "completedAt": "...",
  "errorMessage": null,
  "summary": {
    "totalTestClassesInRepo": 1,
    "selectedTestCount": 1,
    "skippedTestCount": 0,
    "passedTests": 1,
    "failedTests": 0,
    "totalExecutionTimeMs": 162
  },
  "warnings": [
    "Build or resource file changed (e.g., pom.xml/resources). Falling back to selecting all tests."
  ],
  "changedFiles": [
    { "filePath": "src/main/java/com/mycompany/app/App.java", "changeType": "MODIFIED", "oldFilePath": null }
  ],
  "impactedClasses": {
    "com.mycompany.app.App": 0,
    "com.mycompany.app.AppTest": 1
  },
  "selectedTests": [
    {
      "testClass": "com.mycompany.app.AppTest",
      "priority": "HIGH",
      "dependencyDistance": 1,
      "reason": "Directly depends on a changed class"
    }
  ],
  "executionResults": [
    {
      "testClass": "com.mycompany.app.AppTest",
      "status": "PASSED",
      "testsRun": 2,
      "failures": 0,
      "errors": 0,
      "skipped": 0,
      "executionTimeMs": 162,
      "errorMessage": null
    }
  ],
  "dependencyEdges": [
    {
      "source": "com.mycompany.app.AppTest",
      "target": "com.mycompany.app.App",
      "relationshipType": "REFERENCE"
    }
  ]
}
```

> `GET /api/analyses` (list endpoint) omits heavy detail fields (`warnings`, `changedFiles`, `impactedClasses`, `selectedTests`, `executionResults`, `dependencyEdges`), returning `null` for them. Legacy stored results created before dependency-edge export return `dependencyEdges: null`.

**AI Explanation — `POST /api/analyses/{id}/explanation`**
```json
// Response (200)
{
  "analysisId": 18,
  "model": "gemini-3.1-flash-lite",
  "generatedAt": "...",
  "why": "...",
  "changed": "...",
  "impact": "...",
  "failure": null,
  "disclaimer": "AI-generated explanation based solely on stored analysis metadata. It explains results and never selects, skips, or executes tests."
}
```

Notable error responses on `/explanation`: `503` (disabled, missing key/model, or provider unavailable), `409` (analysis still `PENDING` or `RUNNING`), `429` (Gemini quota/rate limit), `504` (timeout), `502` (empty or malformed model JSON).

### Engine CLI Contract (`test-engine.jar`)

```powershell
java -jar test-engine/target/test-engine.jar --input request.json --output response.json
```

`request.json`:
```json
{
  "repoPath": "/path/to/local-clone",
  "baseRef": "3aa304a",
  "targetRef": "d77fbf2",
  "executeTests": false,
  "timeoutSeconds": 300
}
```

---

## 19. Testing Instructions

All automated tests run offline — they do **not** require PostgreSQL, Docker, or a live Gemini API key.

### Test Engine

```powershell
Set-Location test-engine
mvn clean test
mvn package -DskipTests   # rebuilds target/test-engine.jar
```

Covers test discovery, Java 25 parsing & compact source / module-import limitations, module-scoped identity boundaries, dependency mapping, dependency-edge extraction & 500-edge cap truncation, Git change detection, selection prioritization, and conservative fallback regressions.

### Backend

```powershell
Set-Location backend
mvn clean test
```

Runs against an in-memory H2 database (`MODE=PostgreSQL`) with mocked/fake subprocesses and mocked `ChatModel`:
- `BackendApplicationTests` — Spring Boot `4.2.1` + Spring AI `2.1.1` context load with AI disabled
- `EngineExecutionServiceTest` — CLI invocation, JSON validation, bounded output, timeout/interruption tree termination, temp cleanup, edge deserialization & legacy compatibility
- `RepositoryWorkspaceServiceTest` — URL validation and workspace safety
- `AnalysisIntegrationFlowTest` — post-commit execution outside DB transactions, Git ref validation, persistence, detail vs. list DTOs, executor rejection, Windows read-only `.git` cleanup, legacy JSON compatibility
- `DockerSandboxExecutorTest` — security flags, fail-closed checks, mixed-build classification, traversal/symlink rejection, XXE/malformed/oversized XML, timeout/interruption cleanup, coordinator double-flag gate
- `AnalysisExplanationPromptBuilderTest` & `AnalysisExplanationServiceTest` — prompt capping, untrusted-data tag neutralization, disabled/missing-key/model checks, `PENDING`/`RUNNING` `409`, mocked success, malformed `502`, quota `429` redaction, timeout `504`

### Frontend

```powershell
Set-Location frontend
npm run lint
npm run build
```

---

## 20. Sample Analysis Scenarios

### Scenario A — Passing Maven Analysis (`jenkins-docs/simple-java-maven-app`)

- **Repository:** `https://github.com/jenkins-docs/simple-java-maven-app`
- **Refs:** `3aa304a` → `d77fbf2`
- **Changed files:** `jenkins/Jenkinsfile`, `pom.xml`, `src/main/java/com/mycompany/app/App.java`
- **Warning:** Conservative fallback armed because `pom.xml` changed.
- **Impacted classes:** `com.mycompany.app.App` (distance `0`), `com.mycompany.app.AppTest` (distance `1`)
- **Verified edge:** `com.mycompany.app.AppTest → com.mycompany.app.App` (`REFERENCE`)
- **Selected test:** `com.mycompany.app.AppTest` (`HIGH`, distance `1`, `"Directly depends on a changed class"`)
- **Offline Docker sandbox result:** `PASSED` — `Tests run: 2, Failures: 0, Errors: 0, Skipped: 0`

### Scenario B — Controlled Failing JUnit Assertion (Verified via `test-engine.jar` + Hardened Docker Sandbox)

Using an isolated local clone of `jenkins-docs/simple-java-maven-app` (`d77fbf2` on `master` → controlled 1-line bug commit `49f3c29` on a local branch):

```diff
-    private static final String MESSAGE = "Hello World!";
+    private static final String MESSAGE = "Hello ImpacTest Bug!";
```

- **Base (`d77fbf2`) in Docker:** `PASSED` (`2` run, `0` failures, `0` errors, exit `0`)
- **`test-engine.jar` (`d77fbf2 → 49f3c29`):** `SUCCESS`, `warnings: []` (clean selective run, no fallback), `App.java` modified, `AppTest → App` (`REFERENCE`), selected `com.mycompany.app.AppTest` (`HIGH`, distance `1`)
- **Target (`49f3c29`) in Docker:** `FAILED` (`2` run, `1` failure, `0` errors, exit `1`)
- **Surefire XML failure extracted:**
  ```text
  org.opentest4j.AssertionFailedError: expected: <Hello World!> but was: <Hello ImpacTest Bug!>
      at com.mycompany.app.AppTest.testAppMessage(AppTest.java:23)
  ```

*(Note: Production ImpacTest accepts only public `https://github.com/...` URLs, so Scenario B was verified locally through `test-engine.jar` and the hardened Docker sandbox container rather than persisted via a local `file://` URL.)*

---

## 21. Screenshots

Add captured screenshots under `docs/screenshots/` and link them below:

| View | Placeholder |
| --- | --- |
| **Landing / Authentication** | `![Landing and Login](docs/screenshots/01-landing-auth.png)` |
| **Dashboard Overview** | `![Dashboard](docs/screenshots/02-dashboard.png)` |
| **Repositories** | `![Repositories](docs/screenshots/03-repositories.png)` |
| **New Analysis (Live Polling)** | `![New Analysis](docs/screenshots/04-new-analysis.png)` |
| **Results & Interactive Dependency Graph** | `![Results Dependency Graph](docs/screenshots/05-results-dependency-graph.png)` |
| **Dependency Graph Node Inspector** | `![Node Details Panel](docs/screenshots/06-node-details-panel.png)` |
| **Test Execution Results** | `![Test Execution](docs/screenshots/07-test-execution.png)` |
| **AI Explanation Panel (Gemini)** | `![AI Explanation](docs/screenshots/08-ai-explanation.png)` |
| **Analysis History** | `![Analysis History](docs/screenshots/09-history.png)` |

---

## 22. Current Limitations & Future Improvements

### Current Limitations
- **Maven-only sandbox execution:** Non-Maven modules (Gradle, Ant, Bazel, SBT, unrecognized) are detected and reported as unsupported `Status.ERROR` entries with warnings rather than executed.
- **Public GitHub HTTPS URLs only:** Private repositories, SSH URLs, GitLab/Bitbucket, and local `file://` paths are intentionally rejected by `RepositoryRequest` and `RepositoryWorkspaceService`.
- **Single-JDK sandbox image:** `impactest-sandbox:3.9.16-jdk25` provides JDK 25 / Maven 3.9.16 only; repositories requiring older JDKs or glibc native plugins may fail under Alpine/musl.
- **Offline cache management:** Dependencies must be pre-warmed into the dedicated read-only Maven cache before running tests with `--network=none`.
- **Static analysis granularity:** `JavaClassInfo.superTypes` combines `extends` and `implements` into a single `SUPERTYPE` label; conservative fallback selects all tests on build/resource/config changes, parse errors, compact source test files, or module imports.
- **Dependency graph cap:** Impacted subgraph edges are capped at `500` edges (with a warning on truncation).
- **On-demand uncached AI explanations:** Explanations are not yet persisted or cached in PostgreSQL, and there is no per-user rate limit beyond provider quotas. Prompts include analysis metadata only (not source diffs).
- **SDK socket timeouts & retries:** `spring.ai.retry.max-attempts=1` disables Spring AI's retry loop, while `com.google.genai` OkHttp uses infinite socket timeouts unless configured on a custom `Client` bean (outer `Future.get` enforces the 30 s service timeout).
- **Hard-crash workspace cleanup:** `finally` cleans up workspaces on all normal and error paths, but a hard JVM kill (`SIGKILL`/power loss) can leave orphaned folders inside `workspaces/`.
- **Single-host Docker isolation:** Containers share the host Linux kernel; public multi-tenant deployments should pair sandboxing with stronger isolation (e.g., gVisor, Kata Containers, or Firecracker).
- **Skipped test names:** The backend returns `skippedTestCount` without individual skipped test class names/reasons.

### Planned Improvements
- Gradle/multi-JDK sandbox runner images and automated dependency-cache provisioning.
- Persistent caching and per-user rate limiting for AI explanations.
- Separate `EXTENDS` vs. `IMPLEMENTS` edge types and finer-grained method-level impact analysis.
- Explicit skipped-test breakdown in API responses and UI.
- Stronger multi-tenant sandbox isolation and startup cleanup of orphaned workspace folders.
- Code splitting in the Vite frontend bundle and automated CI workflow for `test-engine`, `backend`, and `frontend`.

---

## 23. Contribution Guidelines

1. Fork the repository and create a feature branch from `main` (e.g., `git checkout -b feat/your-feature`).
2. Keep changes scoped to the relevant module (`frontend/`, `backend/`, `test-engine/`, or `infrastructure/`).
3. Preserve core architectural boundaries:
   - Keep test selection deterministic inside `test-engine/`.
   - Never let AI select, skip, or execute tests.
   - Keep `execute-tests`, `sandbox.enabled`, and `ai.enabled` disabled by default.
   - Never mount host `~/.m2/repository` writable or `/var/run/docker.sock` into containers.
   - Never commit credentials, `.env.local`, API keys, or temporary workspaces.
4. Run the relevant verification checks before opening a pull request:
   - `test-engine`: `mvn clean test` and `mvn package -DskipTests`
   - `backend`: `mvn clean test`
   - `frontend`: `npm run lint` and `npm run build`
5. Open a pull request describing the change, motivation, and test results.

---

## 24. License

No `LICENSE` file is currently configured in this repository. All rights are reserved by the author until a license is explicitly added.

---

## 25. Author

**Rohit Kumawat**
- GitHub: [@rohitkumawat-devs](https://github.com/rohitkumawat-devs)
- Project Repository: [ImpacTest](https://github.com/rohitkumawat-devs/ImpacTest)
