#!/usr/bin/env bash
# Security scans: the same commands on a laptop (make security) and in CI (ci.yml job "security", security.yml, release.yml). WP-X1, Java side.
#
#   scripts/security.sh secrets       gitleaks over the whole git history, rules and allow-list in .gitleaks.toml
#   scripts/security.sh deps          Trivy over the working tree: known vulnerabilities of the dependencies in the POMs, misconfiguration of the Dockerfiles
#   scripts/security.sh image <ref>   Trivy over a built image: operating-system packages and the jars inside (make security-images builds all four)
#   scripts/security.sh all           secrets, then deps
#
# What fails: a vulnerability of severity HIGH or CRITICAL that has a fixed version (unfixed ones are not actionable: they are in the report of a
# scheduled run, not in the way of a merge), a misconfiguration of that severity, any secret that the rules find. An exception goes into
# .trivyignore.yaml (with a statement and an expiry date) or .gitleaks.toml (with a description); docs/SECURITY-SCANNING.md says how.
#
# Both tools run from pinned container images, so nobody needs a Go toolchain and every machine runs the same version. Renovate keeps the two
# lines below current (.github/renovate.json5). Needs Docker; the first run downloads the vulnerability database (cached in $TRIVY_CACHE_DIR).
set -euo pipefail

GITLEAKS_IMAGE="ghcr.io/gitleaks/gitleaks:v8.30.1"
TRIVY_IMAGE="ghcr.io/aquasecurity/trivy:0.76.1"

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CACHE="${TRIVY_CACHE_DIR:-${XDG_CACHE_HOME:-$HOME/.cache}/wallpaperhub-trivy}"
SEVERITY="HIGH,CRITICAL"

command -v docker > /dev/null || { echo "security: docker is needed (both scanners run as containers)" >&2; exit 2; }

secrets() {
  echo "security: secrets in the history ($GITLEAKS_IMAGE)"
  # Read-only mount; git refuses a repository of another owner unless it is told that the path is safe (the container runs as root).
  # --redact: a finding names the file, the line and the rule, never the value (a secret must not end up in a CI log).
  docker run --rm -v "$ROOT:/repo:ro" \
    -e GIT_CONFIG_COUNT=1 -e GIT_CONFIG_KEY_0=safe.directory -e GIT_CONFIG_VALUE_0=/repo \
    "$GITLEAKS_IMAGE" git /repo --config /repo/.gitleaks.toml --redact --no-banner --verbose --exit-code 1
}

# Trivy as the current user (files in the cache stay yours), with the cache mounted. Arguments: extra docker options, then "--", then Trivy's.
trivy() {
  local docker_args=()
  while [ "$1" != "--" ]; do docker_args+=("$1"); shift; done
  shift
  mkdir -p "$CACHE"
  docker run --rm --user "$(id -u):$(id -g)" -e HOME=/tmp -e TRIVY_CACHE_DIR=/cache -e TRIVY_NO_PROGRESS=true \
    -v "$CACHE:/cache" -v "$ROOT/.trivyignore.yaml:/ignore.yaml:ro" "${docker_args[@]}" "$TRIVY_IMAGE" "$@"
}

# The databases come from a registry that now and then answers 429 or a time-out: three tries, then the scan fails with that reason.
download() {
  local what="$1" try
  for try in 1 2 3; do
    if trivy -- image "--download-$what-only" --quiet; then return 0; fi
    echo "security: the download of the $what failed (try $try of 3)" >&2
    sleep $((try * 15))
  done
  echo "security: could not download the $what" >&2
  return 1
}

deps() {
  echo "security: dependencies and Dockerfiles ($TRIVY_IMAGE)"
  download db
  # .template is the template's own checkout (its lane, scanned there); target/ is build output.
  trivy -v "$ROOT:/repo:ro" -- fs /repo --scanners vuln,misconfig --severity "$SEVERITY" --ignore-unfixed --exit-code 1 \
    --skip-db-update --skip-java-db-update --ignorefile /ignore.yaml \
    --skip-dirs '**/.template' --skip-dirs '**/target' --skip-dirs '**/.git'
}

image() {
  local ref="${1:?usage: scripts/security.sh image <image reference>}" dir
  echo "security: image $ref ($TRIVY_IMAGE)"
  download db
  download java-db
  # The image goes to Trivy as a file, so the container needs no access to the Docker socket.
  dir="$(mktemp -d)"
  trap 'rm -rf "$dir"' RETURN
  docker save "$ref" -o "$dir/image.tar"
  trivy -v "$dir:/scan:ro" -- image --input /scan/image.tar --scanners vuln --severity "$SEVERITY" --ignore-unfixed --exit-code 1 \
    --skip-db-update --skip-java-db-update --ignorefile /ignore.yaml
}

case "${1:-}" in
  secrets) secrets ;;
  deps) deps ;;
  image) shift; image "$@" ;;
  all) secrets; deps ;;
  *) sed -n '2,8p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//' >&2; exit 2 ;;
esac
