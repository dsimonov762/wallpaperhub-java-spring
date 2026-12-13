#!/usr/bin/env bash
# After `make test` / `make build`: a run in which tests were skipped is not a green run. The tests that need Docker skip themselves
# when Testcontainers finds none (on CI DockerInCiTest fails instead), and on a developer machine that can happen for a moment
# while Docker Desktop is busy: the build stays green and the integration tests silently did not run.
# On a machine without Docker: ALLOW_SKIPPED=1 make test
set -eu
cd "$(dirname "$0")/.."
skipped=$(grep -l 'Skipped: [1-9]' ./*/target/surefire-reports/*.txt 2>/dev/null || true)
if [ -n "$skipped" ] && [ "${ALLOW_SKIPPED:-}" != "1" ]; then
  echo "FAILED: tests were skipped, most likely because Testcontainers found no Docker:" >&2
  echo "$skipped" >&2
  echo "Check 'docker info' and run again; on a machine without Docker: ALLOW_SKIPPED=1 make test" >&2
  exit 1
fi
