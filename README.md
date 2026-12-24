# TestScope – Intelligent Test Impact Analysis Platform

> *See the impact. Run the right tests.*

## Overview

**TestScope** is a full-stack Intelligent Test Impact Analysis Platform designed to help engineering teams identify which tests are affected by code changes—so they can run the right tests faster, get quicker feedback, and cut unnecessary CI/CD execution time.

The repository uses a clean monorepo layout so both developers can build and iterate on their respective modules in parallel with clear boundaries and minimal merge conflicts.

## Technology Stack

| Layer | Technology |
| --- | --- |
| **Frontend** | React, Vite, Tailwind CSS |
| **Backend** | Java, Spring Boot, Maven |
| **Database** | PostgreSQL |
| **Architecture** | Monorepo |

## Repository Structure

```text
ImpacTest/
├── frontend/          # Web dashboard (React + Vite + Tailwind CSS)
├── backend/           # REST APIs, database layer, and AI integration (Java Spring Boot + Maven)
├── test-engine/       # Test impact analysis engine
├── infrastructure/    # Deployment, database, and platform engineering configuration
├── docs/              # Architecture notes, API contracts, and shared documentation
├── .gitignore
└── README.md
```

## Team Ownership & Parallel Workflow

- **Platform & Full-Stack (Person 2):** Platform engineering (`infrastructure/`), backend APIs and database (`backend/`), AI integration, and frontend dashboard (`frontend/`).
- **Test Engine (Person 1):** Isolated test impact analysis logic (`test-engine/`).
- **Shared Docs (`docs/`):** Use this folder to keep API contracts, data schemas, and integration notes aligned between modules.

Keeping changes scoped to module folders and working on feature branches helps both developers progress simultaneously without stepping on each other's work.

## Project Status

**Initial Setup Complete** — Only the monorepo directory skeleton, documentation baseline, and `.gitignore` are currently in place. Application code has not been generated yet.
