#!/usr/bin/env bash
# Security scans: the same commands on a laptop (make security) and in CI (ci.yml job "security", security.yml, release.yml). WP-X1, Java side.
#
#   scripts/security.sh secrets       gitleaks over the whole git history, rules and allow-list in .gitleaks.toml
#   scripts/security.sh dockerfiles   Trivy over the working tree: misconfiguration of the Dockerfiles (no network, no database)
#   scripts/security.sh image <ref>   Trivy over a built image: operating-system packages and the jars inside, which is where the vulnerable
#                                     dependencies show (make security-images builds all four; ci.yml scans the image of each conformance job)
#   scripts/security.sh all           secrets, then dockerfiles
#
# What fails: a vulnerability of severity HIGH or CRITICAL that has a fixed version (unfixed ones are not actionable), a misconfiguration of that
# severity, any secret that the rules find. The POMs are not scanned on their own: Trivy resolves them through Maven Central, which answers 429 to
# shared CI addresses (docker/mvnw-retry.sh exists for that), and the image shows what is really shipped, shaded copies included. An exception goes into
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

dockerfiles() {
  echo "security: Dockerfiles ($TRIVY_IMAGE)"
  # The checks that ship inside Trivy (--skip-check-update): the same on every run, and no download that can answer 429.
  # .template is the template's own checkout (its lane, scanned there); target/ is build output.
  # `trivy config` looks at configuration files only: unlike `fs --scanners misconfig` it does not read the POMs (and so does not ask Maven Central).
  trivy -v "$ROOT:/repo:ro" -- config /repo --severity "$SEVERITY" --exit-code 1 --skip-check-update \
    --skip-dirs '**/.template' --skip-dirs '**/target' --skip-dirs '**/.git'
}

image() {
  local ref="${1:?usage: scripts/security.sh image <image reference>}" dir status=0
  echo "security: image $ref ($TRIVY_IMAGE)"
  download db
  download java-db
  # The image goes to Trivy as a file, so the container needs no access to the Docker socket.
  dir="$(mktemp -d)"
  trap 'rm -rf "$dir"' RETURN
  docker save "$ref" -o "$dir/image.tar"
  local args=(image --input /scan/image.tar --scanners vuln --severity "$SEVERITY" --ignore-unfixed
    --skip-db-update --skip-java-db-update --ignorefile /ignore.yaml)
  trivy -v "$dir:/scan:ro" -- "${args[@]}" --exit-code 1 || status=$?
  if [ "$status" -ne 0 ]; then
    # The table names a jar by its file name only; this says where inside the image each package lies (a shaded copy cannot be pinned in a POM).
    echo "security: where the packages above are (id, package, installed version, path):"
    trivy -v "$dir:/scan:ro" -- "${args[@]}" --exit-code 0 --quiet --format template \
      --template '{{ range . }}{{ range .Vulnerabilities }}{{ .VulnerabilityID }} {{ .PkgName }} {{ .InstalledVersion }} {{ .PkgPath }}{{ println }}{{ end }}{{ end }}' || true
  fi
  return "$status"
}

case "${1:-}" in
  secrets) secrets ;;
  dockerfiles) dockerfiles ;;
  image) shift; image "$@" ;;
  all) secrets; dockerfiles ;;
  *) sed -n '2,8p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//' >&2; exit 2 ;;
esac
