#!/bin/sh
set -eu

# ImpacTest sandbox test runner.
#
# Usage:
#   run-tests.sh <project-dir> <comma-separated-test-class-fqns>
#
# Arguments:
#   <project-dir>   Path to a Maven project directory under /workspace containing pom.xml.
#   <test-filter>   Comma-separated list of fully qualified Java test class names
#                   (strict allowlist; no wildcards, method selectors, spaces, or shell chars).
#
# Environment variables:
#   MAVEN_OFFLINE     "true" (default) passes -o so Maven never attempts network downloads.
#                     "false" is intended only for trusted operator cache-warming runs.
#   MAVEN_REPO_LOCAL  Optional absolute path to the Maven local repository cache
#                     (defaults to ${MAVEN_USER_HOME:-/home/sandbox/.m2}/repository).
#
# Surefire XML report output:
#   When maven-surefire-plugin executes the selected tests, it writes XML reports to:
#     <project-dir>/target/surefire-reports/TEST-<fully.qualified.TestClass>.xml
#   For multi-module reactor builds, each submodule writes to its own:
#     <submodule>/target/surefire-reports/TEST-<fully.qualified.TestClass>.xml
#   JUnit 5 @Nested test classes additionally produce:
#     TEST-<fully.qualified.TestClass>$<NestedClass>.xml
#   The container caller should parse these reports with an XXE-safe XML parser and
#   cross-check Maven's exit code (returned verbatim by this script).
#
# Exit codes:
#   2          Invalid or unsafe input arguments / missing pom.xml.
#   Otherwise  Exact exit status returned by `mvn`.

MAX_FILTER_LENGTH=8192
FQN_PATTERN='^[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)*$'
NL=$(printf '\n_')
NL=${NL%_}

die() {
    printf 'run-tests.sh error: %s\n' "$1" >&2
    exit 2
}

if [ "$#" -ne 2 ]; then
    die "Usage: run-tests.sh <project-dir> <comma-separated-test-class-fqns>"
fi

PROJECT_DIR=$1
TEST_FILTER=$2

# Validate project directory argument.
if [ -z "$PROJECT_DIR" ]; then
    die "Project directory must not be empty."
fi
case "$PROJECT_DIR" in
    -*)
        die "Project directory must not start with '-'."
        ;;
    *"$NL"*)
        die "Project directory must not contain newlines."
        ;;
esac
if [ ! -d "$PROJECT_DIR" ]; then
    die "Project directory does not exist: $PROJECT_DIR"
fi

REAL_DIR=$(CDPATH= cd -- "$PROJECT_DIR" && pwd -P)
case "$REAL_DIR" in
    /workspace|/workspace/*)
        ;;
    *)
        die "Project directory must reside under /workspace."
        ;;
esac

if [ ! -f "$REAL_DIR/pom.xml" ]; then
    die "No pom.xml found in project directory: $REAL_DIR"
fi

# Validate test filter strictly before passing to Maven -Dtest.
if [ -z "$TEST_FILTER" ]; then
    die "Test filter must not be empty."
fi
if [ "${#TEST_FILTER}" -gt "$MAX_FILTER_LENGTH" ]; then
    die "Test filter exceeds maximum length ($MAX_FILTER_LENGTH)."
fi
case "$TEST_FILTER" in
    -*)
        die "Test filter must not start with '-'."
        ;;
    ,*|*,|*,,*)
        die "Test filter must not contain empty entries."
        ;;
    *"$NL"*)
        die "Test filter must not contain newlines."
        ;;
esac

set -f
OLD_IFS=$IFS
IFS=,
for test_class in $TEST_FILTER; do
    if [ -z "$test_class" ]; then
        IFS=$OLD_IFS
        die "Test filter must not contain empty entries."
    fi
    if ! printf '%s\n' "$test_class" | grep -Eq "$FQN_PATTERN"; then
        IFS=$OLD_IFS
        die "Invalid test class identifier: $test_class"
    fi
done
IFS=$OLD_IFS

# Validate Maven local repository path.
REPO_LOCAL=${MAVEN_REPO_LOCAL:-${MAVEN_USER_HOME:-/home/sandbox/.m2}/repository}
case "$REPO_LOCAL" in
    /*)
        ;;
    *)
        die "MAVEN_REPO_LOCAL must be an absolute path."
        ;;
esac
case "$REPO_LOCAL" in
    *..*|*"$NL"*)
        die "MAVEN_REPO_LOCAL must not contain '..' or newlines."
        ;;
esac

# Validate MAVEN_OFFLINE flag.
OFFLINE_FLAG=${MAVEN_OFFLINE:-true}
case "$OFFLINE_FLAG" in
    true|false)
        ;;
    *)
        die "MAVEN_OFFLINE must be 'true' or 'false'."
        ;;
esac

# Execute Maven directly with positional parameters (no eval, no shell string construction).
set -- -B -ntp \
    "-Dmaven.repo.local=${REPO_LOCAL}" \
    "-Dtest=${TEST_FILTER}" \
    "-DfailIfNoTests=false"

if [ "$OFFLINE_FLAG" = "true" ]; then
    set -- -o "$@"
fi

cd -- "$REAL_DIR"
exec mvn "$@" test
