# ImpacTest

### Intelligent Test Impact Analysis Platform for Java Projects

**Analyze code changes. Identify affected tests. Execute only what matters.**

ImpacTest is a test impact analysis platform designed for Java projects using Maven and JUnit 5. It analyzes Git changes, builds a dependency graph, identifies potentially affected tests, and selectively executes them inside an isolated Docker sandbox.

Instead of running the entire test suite after every code change, ImpacTest uses dependency analysis to determine which tests are relevant to the modified code.

It also integrates Google Gemini to generate explanations of the analysis results. Importantly, AI is strictly read-only: test selection and execution decisions are made by the deterministic analysis engine, never by the AI model.

---

## Table of Contents

1. [Overview](#overview)
2. [Problem Statement](#problem-statement)
3. [How ImpacTest Works](#how-impactest-works)
4. [Key Features](#key-features)
5. [System Architecture](#system-architecture)
6. [Test Impact Analysis Algorithm](#test-impact-analysis-algorithm)
7. [Technology Stack](#technology-stack)
8. [Docker Sandbox and Security](#docker-sandbox-and-security)
9. [AI Integration](#ai-integration)
10. [Project Structure](#project-structure)
11. [Prerequisites](#prerequisites)
12. [Installation and Setup](#installation-and-setup)
13. [Running the Application](#running-the-application)
14. [Analysis Workflow](#analysis-workflow)
15. [Testing](#testing)
16. [API Overview](#api-overview)
17. [Sample Analysis Scenarios](#sample-analysis-scenarios)
18. [Screenshots](#screenshots)
19. [Current Limitations](#current-limitations)
20. [Future Improvements](#future-improvements)
21. [Contributing](#contributing)
22. [License](#license)
23. [Author](#author)

---

## 1. Overview

ImpacTest automates the process of identifying and executing tests affected by changes in a Java codebase.

Traditional testing workflows often execute every test after a code modification, even when most tests are unrelated to the changes.

ImpacTest addresses this inefficiency through static dependency analysis and reverse graph traversal.

### Core workflow

- Connect a GitHub repository.
- Select the base and target commits.
- Detect modified Java files using Git diff.
- Parse Java source files and construct a dependency graph.
- Identify tests affected by the modified classes.
- Execute selected tests in a Docker sandbox.
- Collect and display execution results.
- Generate an optional AI-powered explanation.

## 2. Problem Statement

In large software projects, test suites can contain hundreds or thousands of test cases.

Running the entire test suite after every code modification creates several problems:

- Increased CI/CD execution time.
- Unnecessary consumption of computational resources.
- Slower developer feedback.
- Repeated execution of unrelated tests.
- Difficulty understanding the relationship between code changes and test failures.

**The objective of ImpacTest is to reduce unnecessary test execution while maintaining a conservative approach to test selection.**

## 3. How ImpacTest Works

ImpacTest follows a deterministic analysis pipeline.

1. **Change Detection:** JGit compares two commits and identifies changed files, including renamed files.
2. **Source Analysis:** JavaParser parses Java source files and extracts class and dependency information.
3. **Graph Construction:** JGraphT represents relationships between production classes and test classes.
4. **Impact Detection:** Reverse Breadth-First Search identifies tests connected to modified production classes.
5. **Conservative Selection:** When dependency information is incomplete or uncertain, the engine uses conservative fallback rules to avoid silently excluding potentially relevant tests.
6. **Test Execution:** Selected tests are executed in an isolated Docker environment.
7. **Result Collection:** Surefire reports are parsed to collect test execution statistics.
8. **AI Explanation:** Gemini explains the deterministic results without influencing test selection.

## 4. Key Features

| Feature | Description |
|---|---|
| Git Integration | Compare repository commits and detect changes |
| Static Analysis | Parse Java source files using JavaParser |
| Dependency Graph | Model relationships using JGraphT |
| Impact Analysis | Identify affected tests using reverse BFS |
| Conservative Fallback | Handle uncertain dependency information safely |
| Selective Execution | Execute relevant tests instead of the entire suite |
| Docker Sandbox | Isolate test execution |
| AI Explanation | Generate human-readable analysis explanations |
| Analysis History | Review previous analysis results |
| Interactive Dashboard | Visualize analysis metrics and results |
| Dependency Visualization | Explore relationships between classes and tests |

## 5. System Architecture

```mermaid
flowchart TB
    U["Developer"] --> F["React Frontend"]
    F --> B["Spring Boot Backend"]

    B --> A["Authentication and API Layer"]
    B --> R["Repository Management"]
    B --> S["Analysis Service"]

    S --> G["Git Change Detection - JGit"]
    S --> P["Java Source Parsing - JavaParser"]
    P --> D["Dependency Graph - JGraphT"]
    D --> T["Test Impact Selector"]

    T --> E["Test Execution Service"]
    E --> X["Docker Sandbox"]
    X --> M["Maven and JUnit 5"]

    M --> Q["Surefire Reports"]
    Q --> B

    B --> DB[("PostgreSQL")]
    B --> AI["Gemini AI - Read Only Explanation"]

    B --> F
```

### Architecture responsibilities

- **Frontend:** Repository management, analysis initiation, result visualization and user interaction.
- **Backend:** REST APIs, authentication, repository management, orchestration and persistence.
- **Test Engine:** Deterministic Java dependency analysis and test selection.
- **Docker Sandbox:** Controlled execution of selected tests.
- **PostgreSQL:** Persistent application data.
- **Gemini:** Explanations of already-generated analysis results.

## 6. Test Impact Analysis Algorithm

The analysis engine is the core of ImpacTest.

### 6.1 Git Change Detection

JGit compares the base and target commits to identify:

- Added files.
- Modified files.
- Deleted files.
- Renamed files.

Only relevant Java source changes are passed into the analysis pipeline.

### 6.2 Java Source Parsing

JavaParser analyzes source files and extracts information such as:

- Class declarations.
- Method declarations.
- Imports.
- Method calls.
- Inheritance relationships.
- Interface implementations.
- Type references.

### 6.3 Dependency Graph Construction

JGraphT is used to construct a directed dependency graph.

The graph represents relationships between production classes and test classes.

The engine models multiple relationship types, including:

- Method calls.
- Type references.
- Inheritance.
- Interface implementation.
- Field references.
- Constructor-related dependencies.

Relationship precedence and module-scoped identity keys help maintain consistent dependency information.

### 6.4 Reverse Breadth-First Search

After identifying changed production classes, the engine traverses the dependency graph in reverse to identify potentially affected tests.

```mermaid
flowchart TD
    A["Git Changes Detected"] --> B["Identify Changed Classes"]
    B --> C["Build Dependency Graph"]
    C --> D["Start Reverse BFS"]
    D --> E{"Affected Test Found?"}
    E -->|Yes| F["Add Test to Selection"]
    E -->|No| G["Continue Traversal"]
    F --> G
    G --> H["Apply Conservative Fallback"]
    H --> I["Generate Test Selection"]
    I --> J["Execute Selected Tests"]
```

### 6.5 Conservative Fallback

Static analysis cannot always resolve every dependency.

ImpacTest uses conservative fallback rules when information is incomplete or ambiguous.

This is important because incorrectly excluding a relevant test can hide a regression.

The engine also applies a graph edge limit to control analysis complexity.

**Key principle:** Test selection is deterministic and independent of AI-generated recommendations.

## 7. Technology Stack

| Layer | Technologies |
|---|---|
| Frontend | React 19, Vite 8 |
| Styling | Tailwind CSS v4 |
| Routing | React Router 7 |
| HTTP Client | Axios |
| Data Visualization | Recharts 3 |
| Dependency Visualization | React Flow |
| Backend | Java, Spring Boot |
| Backend APIs | Spring Web |
| Persistence | Spring Data JPA, Hibernate |
| Database | PostgreSQL |
| Authentication | JWT |
| AI Integration | Spring AI, Google Gemini |
| Git Analysis | JGit |
| Java Parsing | JavaParser 3.29.0 |
| Graph Processing | JGraphT |
| Test Framework | JUnit 5 |
| Build Tool | Maven |
| Test Execution | Docker |
| Version Control | Git and GitHub |

## 8. Docker Sandbox and Security

Executing code from external repositories requires isolation.

ImpacTest uses Docker to execute selected tests in a controlled environment.

The sandbox incorporates runtime restrictions such as:

- Network isolation.
- CPU and memory limits.
- Process limits.
- Dropped Linux capabilities.
- Read-only filesystem configuration.
- Restricted temporary writable directories.
- No-new-privileges security settings.

Additional safeguards include:

- Input validation.
- Symlink validation.
- Controlled execution timeouts.
- Bounded output capture.
- Safe Surefire XML parsing.
- Protection against XML external entity processing.

Test execution is controlled through a dual-flag gate. The configured execution defaults keep test execution disabled unless the required conditions are explicitly enabled.

**Security principle:** External repository code must not be treated as trusted code.

## 9. AI Integration

ImpacTest integrates Spring AI with Google Gemini to make technical analysis results easier to understand.

The AI component explains information already produced by the deterministic engine.

### Responsibilities of AI

- Explain why a test was selected.
- Summarize changed classes.
- Describe potential impact.
- Help interpret test failures.

### Responsibilities of the deterministic engine

- Detect code changes.
- Build the dependency graph.
- Select affected tests.
- Determine which tests execute.
- Produce execution results.

### AI responsibility boundary

```mermaid
flowchart LR
    A["Deterministic Analysis"] --> B["Analysis Results"]
    B --> C["Gemini Explanation"]
    C --> D["Human-Readable Explanation"]

    B --> E["Test Execution"]
    E --> F["Actual Test Results"]

    C -.->|"Cannot control"| E
```

Gemini is not responsible for deciding which tests run. It does not have tool-based authority to invoke the test execution pipeline.

This separation makes the test selection process predictable, reproducible and easier to audit.

## 10. Project Structure

```text
ImpacTest/
│
├── frontend/
│   ├── src/
│   │   ├── components/
│   │   ├── pages/
│   │   ├── services/
│   │   └── data/
│   ├── package.json
│   └── vite.config.js
│
├── backend/
│   ├── src/
│   │   ├── main/
│   │   └── test/
│   └── pom.xml
│
├── test-engine/
│   ├── src/
│   │   ├── main/
│   │   └── test/
│   └── pom.xml
│
├── infrastructure/
│   └── sandbox/
│       ├── Dockerfile
│       └── README.md
│
├── docs/
│   └── screenshots/
│
├── README.md
└── .gitignore
```

## 11. Prerequisites

Install the following before running the project:

- Java JDK 25.
- Maven.
- Node.js and npm.
- PostgreSQL.
- Docker Desktop or a compatible Docker environment.
- Git.

A Google Gemini API key is required for AI explanation functionality.

## 12. Installation and Setup

### Step 1: Clone the repository

```bash
git clone https://github.com/rohitkumawat-devs/ImpacTest.git
cd ImpacTest
```

### Step 2: Configure PostgreSQL

Create a PostgreSQL database:

```sql
CREATE DATABASE impactest_db;
```

Configure the database credentials using environment variables.

### Step 3: Configure backend environment variables

Set the required environment variables:

```env
DB_PASSWORD=your_postgres_password
JWT_SECRET=your_secure_jwt_secret
```

Configure the Gemini API credential using the environment variable expected by your backend configuration.

Do not commit real credentials or API keys.

### Step 4: Build the test engine

```bash
cd test-engine
mvn clean package
```

### Step 5: Build the backend

```bash
cd ../backend
mvn clean package
```

### Step 6: Install frontend dependencies

```bash
cd ../frontend
npm install
```

## 13. Running the Application

Start the services separately.

### Frontend

```bash
cd frontend
npm run dev
```

Frontend development server:

`http://localhost:5173`

### Backend

```bash
cd backend
mvn spring-boot:run
```

Ensure PostgreSQL is running and the required environment variables are configured.

### Docker Sandbox

Build the sandbox image from the repository root:

```bash
docker build -t impactest-sandbox:3.9.16-jdk25 infrastructure/sandbox
```

The sandbox image must be available to the backend execution service.

## 14. Analysis Workflow

1. Register or log in.
2. Open the dashboard.
3. Connect a GitHub repository.
4. Select the repository for analysis.
5. Specify the base and target commits.
6. Start a new analysis.
7. Wait for dependency analysis and test selection.
8. Review the affected test classes and dependency graph.
9. Execute selected tests when execution is enabled.
10. Review execution statistics and failure details.
11. Request an AI explanation to understand the analysis results.

## 15. Testing

### Test Engine

```bash
cd test-engine
mvn clean test
```

### Backend

```bash
cd backend
mvn clean test
```

### Frontend

```bash
cd frontend
npm run lint
npm run build
```

The test engine can also be executed independently using its JSON input/output interface:

```bash
java -jar test-engine/target/test-engine.jar --input request.json --output response.json
```

This allows the analysis engine to be tested independently of the web application.

## 16. API Overview

The backend exposes REST API functionality through controllers covering the following areas:

| Controller | Responsibility |
|---|---|
| HealthController | Application health checks |
| AuthController | Registration and login |
| TestController | Test-related operations |
| RepositoryController | Repository management |
| AnalysisController | Analysis management and execution |
| AnalysisExplanationController | AI-powered explanations |

For exact endpoint paths, HTTP methods and request/response schemas, refer to the corresponding controller implementations in `backend/src/main/java`.

## 17. Sample Analysis Scenarios

The project has been validated using sample Git commit comparisons.

| Scenario | Base Commit | Target Commit | Purpose |
|---|---|---|---|
| Successful analysis | `3aa304a` | `d77fbf2` | Validate normal analysis and selection |
| Controlled failing analysis | `d77fbf2` | `49f3c29` | Validate failure reporting and interpretation |

The controlled failing scenario was verified through local CLI/Docker execution. It should not be represented as a persisted GitHub analysis unless that integration is independently verified.

## 18. Screenshots

Add actual application screenshots to `docs/screenshots/`.

| Screenshot | File |
|---|---|
| Landing and authentication | `01-landing-auth.png` |
| Dashboard | `02-dashboard.png` |
| Repository management | `03-repositories.png` |
| New analysis | `04-new-analysis.png` |
| Dependency graph | `05-results-dependency-graph.png` |
| Node details | `06-node-details-panel.png` |
| Test execution | `07-test-execution.png` |
| AI explanation | `08-ai-explanation.png` |
| Analysis history | `09-history.png` |

Example:

```markdown
![ImpacTest Dashboard](docs/screenshots/02-dashboard.png)
```

## 19. Current Limitations

- Static analysis cannot resolve every possible Java dependency.
- Conservative fallback can select additional tests to reduce the risk of missing relevant tests.
- Analysis performance depends on repository size and dependency complexity.
- Docker execution requires a correctly configured Docker environment.
- The controlled failing scenario is currently verified locally rather than through a persisted GitHub analysis.
- Some future enhancements are required for broader build-system and language support.

## 20. Future Improvements

Potential improvements include:

- Support for Gradle-based Java projects.
- Improved interprocedural dependency analysis.
- Better handling of reflection and dynamically resolved dependencies.
- Incremental dependency graph caching.
- Parallel test execution.
- CI/CD integrations with GitHub Actions.
- Historical test execution analytics.
- More detailed dependency visualization.
- Support for additional JVM languages.
- Improved analysis performance for large repositories.

## 21. Contributing

Contributions, suggestions and bug reports are welcome.

1. Fork the repository.
2. Create a feature branch.
3. Implement and test your changes.
4. Commit your changes.
5. Open a pull request with a clear description.

Please ensure that relevant tests pass before submitting changes.

## 22. License

No `LICENSE` file is currently included in this repository.

The licensing terms should be established before redistributing or reusing the project.

## 23. Author

**Rohit Kumawat**

Computer Science and Engineering Student  
BMS College of Engineering, Bengaluru

GitHub: [@rohitkumawat-devs](https://github.com/rohitkumawat-devs)

Project Repository: [ImpacTest](https://github.com/rohitkumawat-devs/ImpacTest)

---

**ImpacTest — Making software testing more selective, explainable and efficient.**