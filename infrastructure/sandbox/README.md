# ImpacTest Docker Test Sandbox (Phase 1 Infrastructure)

This directory contains the minimal container image and Maven runner script used to execute **selected** Java/JUnit tests inside an isolated Docker container.

> **Status:** Phase 1 infrastructure only. `impactest.analysis.execute-tests` remains `false` in the backend until backend sandbox orchestration (Phase 2) is implemented and verified.

## Files
- `Dockerfile` — minimal Maven `3.9.16` + Eclipse Temurin JDK `25` (Alpine Linux) image running as non-root user `sandbox` (`1000:1000`).
- `run-tests.sh` — POSIX `/bin/sh` entrypoint that validates inputs strictly and executes `mvn -Dtest=... -DfailIfNoTests=false test` directly via `exec` (no `eval`, no shell command string construction).

## Base image choice
`maven:3.9.16-eclipse-temurin-25-alpine@sha256:781f1da87cd3d142e66e47cc149c4582a652fb7f574648206d1e956170c0dc90`

- Matches the repository's host toolchain (`Java 25`, `Maven 3.9.16`).
- Pinned by both exact version tag and multi-arch OCI index digest (never `latest`).
- **Note on Alpine/musl:** If a target repository's Maven plugins rely on glibc native binaries, switch to the pinned Debian/Ubuntu variant `maven:3.9.16-eclipse-temurin-25@sha256:93b8a14ea2f412782e4e842651273b4d903e35cc496284f178fbbe2d67d00976`.

## Build the image

From the repository root:

```powershell
docker build -t impactest-sandbox:3.9.16-jdk25 infrastructure/sandbox
```

## Runner contract (`run-tests.sh`)

```text
run-tests.sh <project-dir> <comma-separated-test-class-fqns>
```

- `<project-dir>` must exist under `/workspace` and contain a `pom.xml`.
- `<test-filter>` must be a comma-separated list of fully qualified Java class names matching `^[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)*$` (no wildcards, method filters, spaces, empty entries, leading `-`, or shell metacharacters).
- Environment variables:
  - `MAVEN_OFFLINE` — defaults to `true` (adds `-o` offline mode). Set to `false` **only** during trusted operator dependency cache-warming runs.
  - `MAVEN_REPO_LOCAL` — absolute path for `-Dmaven.repo.local` (defaults to `/home/sandbox/.m2/repository`).
- Exit codes:
  - `2` for invalid or unsafe inputs / missing `pom.xml`.
  - Otherwise, Maven's exact exit code (propagated via `exec mvn ...`).

### Surefire XML output
When `maven-surefire-plugin` executes selected tests, reports are written to:
- Single-module: `<project-dir>/target/surefire-reports/TEST-<fully.qualified.TestClass>.xml`
- Multi-module reactor: `<submodule>/target/surefire-reports/TEST-<fully.qualified.TestClass>.xml`
- JUnit 5 `@Nested` tests: `TEST-<fully.qualified.TestClass>$<NestedClass>.xml`

The caller must parse these files with an XXE-safe XML parser and cross-check Maven's exit code (non-zero exit overrides any passing XML).

## Intended runtime security restrictions

> **Important:** The `Dockerfile` alone does **not** enforce network, CPU, memory, PID, capability, or filesystem restrictions. Those controls **must** be supplied at `docker run` time by the caller / future backend executor.

Example hardened runtime invocation (PowerShell):

```powershell
$runId = "impactest-run-manual-$([guid]::NewGuid().ToString('N').Substring(0,8))"
$workspace = "C:\path\to\exported-target-ref"   # single analysis workspace only, no .git, no secrets
$m2Cache = "C:\path\to\prewarmed-m2-repository" # read-only operator-managed cache

docker run --rm `
  --name $runId `
  --label impactest.managed=true `
  --network=none `
  --cpus=1.0 `
  --memory=1024m `
  --memory-swap=1024m `
  --pids-limit=256 `
  --user=1000:1000 `
  --cap-drop=ALL `
  --security-opt=no-new-privileges:true `
  --read-only `
  --ulimit nofile=1024:1024 `
  --tmpfs /tmp:rw,noexec,nosuid,size=256m `
  --mount "type=bind,source=$workspace,target=/workspace" `
  --mount "type=bind,source=$m2Cache,target=/m2-cache,readonly" `
  -e MAVEN_OFFLINE=true `
  -e MAVEN_REPO_LOCAL=/m2-cache `
  impactest-sandbox:3.9.16-jdk25 `
  /workspace com.example.MyTest
```

Intended controls enforced at runtime:
- `--network=none` — blocks internet access, host PostgreSQL (`localhost:5433`), LAN, and cloud metadata APIs.
- `--cpus=1.0`, `--memory=1024m`, `--memory-swap=1024m` — caps CPU and RAM without swap thrashing (`MAVEN_OPTS` sets `-Xmx512m` so the JVM fails cleanly inside the cgroup limit).
- `--pids-limit=256` — mitigates fork bombs.
- `--user=1000:1000` — runs as non-root `sandbox`.
- `--cap-drop=ALL` — drops all Linux capabilities.
- `--security-opt=no-new-privileges:true` — blocks privilege escalation via setuid/file capabilities.
- `--read-only` + bounded `--tmpfs /tmp:rw,noexec,nosuid,size=256m` — keeps the root filesystem immutable and caps writable scratch space.
- `--ulimit nofile=1024:1024` — caps open file descriptors.
- **Never** mount `/var/run/docker.sock`, backend `.env`/secrets, host `~/.ssh`, or a writable host `~/.m2/repository` into the container.
- Always run `docker rm -f <containerName>` in cleanup paths on timeout or interruption (killing the `docker` CLI client alone does not stop the container).

## Dependency caching requirements (offline execution)

Because untrusted test containers must run with `--network=none` and `MAVEN_OFFLINE=true`, **all required Maven plugins and test dependencies must already exist in the cache mounted into the container**.

1. **Pre-warm a dedicated cache directory** (separate from the backend/developer `~/.m2/repository`) in a trusted environment or operator step, then mount it **read-only** (`readonly`) as `/m2-cache` with `MAVEN_REPO_LOCAL=/m2-cache`.
2. **Never mount the host/developer `~/.m2/repository` writable** into an untrusted container — malicious build scripts or tests could poison cached JARs used by other projects or the backend itself.
3. **Cache misses fail closed:** When a repository depends on artifacts missing from the offline cache, Maven exits non-zero. Do **not** fall back to unrestricted internet access or host execution.
4. *(Alternative if plugins write metadata to the cache)* Copy the pre-warmed cache into a bounded per-run `--tmpfs`/volume owned by `1000:1000` before running with `-o`.

## Security limitations & notes
- **Shared kernel:** Standard Docker containers share the host Linux kernel. For public multi-tenant SaaS, pair this sandbox with stronger kernel isolation (e.g., gVisor, Kata Containers, or Firecracker).
- **Disk quotas on Windows WSL2:** `--storage-opt size=...` is not portably supported on Docker Desktop WSL2. Mitigate with bounded `--tmpfs`, timeouts, and host disk cleanup.
- **Maven plugin & test code still run inside the container:** With `--read-only` and `--network=none`, untrusted tests can still write arbitrary files inside the mounted `/workspace` (including forging `target/surefire-reports/*.xml` if they exit `0`). Always delete the exported workspace after reading results and cross-check exit codes.
- **Single-project JDK:** Repositories requiring a JDK other than 25 (or older plugins incompatible with JDK 25) may fail compilation or execution; multi-JDK sandbox images can be added in a future phase.
- **Linux file ownership:** On Linux hosts, ensure the exported `/workspace` directory is readable/writable by UID/GID `1000:1000` (Docker Desktop WSL2 bind mounts handle permissions transparently for local testing).
