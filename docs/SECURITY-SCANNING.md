# Security scanning

This is the Java side of the template's [WP-X1](https://github.com/dsimonov762/wallpaperhub-template/blob/master/docs/ROADMAP.md#wp-x1-security-scanning). What GitHub itself switches on (secret scanning with push protection, Dependabot alerts, CodeQL) is described in the template's REPOSITORY.md; this page is about what this repository's own pipeline runs.

## What runs where

| Scan | Tool | Looks at | Runs |
|---|---|---|---|
| Secrets | gitleaks | every commit of the git history | `ci.yml` job `secrets and Dockerfiles` (part of `ok`), `make security`, weekly |
| Dockerfiles | Trivy `config` | misconfiguration of the four Dockerfiles (checks that ship inside Trivy: no network) | the same |
| Images | Trivy `image` | the built image: Ubuntu packages and the jars inside it, which is where vulnerable dependencies show | the end of each `conformance` job of `ci.yml` (part of `ok`), `release.yml` before anything is pushed, weekly and on a pull request that touches a POM or Dockerfile (`security.yml`), `make security-images` |

The POMs are not scanned on their own. Trivy would resolve them through Maven Central, which answers 429 to shared CI addresses (the reason `docker/mvnw-retry.sh` exists), and the image shows what is really shipped, shaded copies included. When an image scan fails, the script prints where in the image each package lies: a copy shaded into another jar cannot be pinned in a POM.

Both tools run from pinned container images named at the top of [`scripts/security.sh`](../scripts/security.sh) (Renovate keeps them current). The script is the only place that knows the flags: a laptop and CI run the same commands. Needs Docker; the first run downloads the vulnerability databases into `~/.cache/wallpaperhub-trivy` (`TRIVY_CACHE_DIR` changes it).

```bash
make security            # secrets in the history, Dockerfiles
make security-images     # builds the four images (slow) and scans each
scripts/security.sh dockerfiles                # only the Dockerfiles
scripts/security.sh image <image reference>   # one image you built yourself
```

## What fails the build

A decision, written down here because the template's roadmap asks for one (the template may turn it into an ADR):

- **Vulnerabilities:** severity **HIGH or CRITICAL** with a **fixed version available**. Unfixed ones (`--ignore-unfixed`) and MEDIUM or lower are not in the way of a merge: nobody can act on the first, and the second would train people to ignore a red check. A scheduled run that is red is a reason to look, not an emergency.
- **Misconfiguration** of the Dockerfiles: HIGH or CRITICAL.
- **Secrets:** any finding. A finding prints the file, the line and the rule, never the value (`--redact`).

A new CVE for a library the code already uses can turn a pull request red that did not touch it. That is the price of the gate. The usual fix is the Renovate pull request that moves Spring Boot (every managed library moves with it). For a library Boot does not manage, or until Boot carries the fix, the parent POM can pin the fixed version with a comment (the block "Fixes ahead of Spring Boot" in `pom.xml` is the example: Tomcat, lz4, snappy and Guava); if no fixed version can be used yet, the exception below buys the time.

## An exception

- **Trivy:** an entry in [`.trivyignore.yaml`](../.trivyignore.yaml) with the id, a **statement** (why it is acceptable, what removes it) and an **expiry date**. After the date the scan fails again.
- **gitleaks:** an entry in [`.gitleaks.toml`](../.gitleaks.toml) with a description. The list holds made-up values of tests and of the examples in the documentation. A real credential never goes there: revoke it, then deal with the history.

An exception is a pull request like any other, so the reviewer sees it.

## Limits

- Not run by the author who wrote it: no Docker in the sandbox. CI ran it first (see STATUS); the owner's `make security` is the second run.
- A base-image vulnerability with a fix in the Ubuntu archive can stop a release before the base image is rebuilt. The answer is the next tag (Renovate), or a dated exception.
- gitleaks reads the history, not files that are not committed yet; a pre-commit hook for the staged files is not there (the template's PRE-COMMIT.md explains why it does not ship one).
- The image scan covers operating-system packages and jars, not secrets inside an image and not the base image's provenance. Images are not signed (cosign): a later step.
- Pinned by tag, not by digest. A tag can move; Renovate can pin digests, which would be the next tightening.
- The Trivy databases come from a public registry, with three tries; a longer outage of it fails the scan with that reason.
- The images the **template** builds and the third-party images of its Compose file are the template's to scan (its X1); this repository only scans what it builds.
