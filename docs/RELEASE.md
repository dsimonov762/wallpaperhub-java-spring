# Release

The four Java services (account, media, catalog, notification) are published as container images to GitHub's registry by [`.github/workflows/release.yml`](../.github/workflows/release.yml). This is the Java side of the template's WP-C1; the decision D-4 (registry, trigger, deploy) was taken by the owner on 2026-12-29: **GHCR, on version tags, no deploy job**.

| | |
|---|---|
| Images | `ghcr.io/dsimonov762/wallpaperhub-java-spring/<service>` for `account`, `media`, `catalog` and `notification` (the gateway is the template's image and is not published from here) |
| Tags | `X.Y.Z` (the git tag without the `v`) and `sha-<12 characters of the commit>`. Never `latest` (pin rule, ADR 0018 of the template) |
| Version | one version for all four: the repository is released as a whole, a tag `v0.2.0` publishes four images `0.2.0` |
| Attached | an SBOM and a provenance attestation per image (BuildKit, stored in the registry next to the image) |
| Not there | a deploy job, dev/staging/production values, a signature (cosign), scanning of the images (the template's X1) |

## Make a release

1. Master is green (`ci / ok`) at the commit you want. The workflow refuses a tag whose commit is not on master or whose `ok` check did not succeed.
2. Tag and push (a plain version, three numbers):

   ```bash
   git fetch origin && git tag v0.1.0 origin/master && git push origin v0.1.0
   ```

3. Actions, workflow *release*: the job *tag is releasable* and then four jobs *image <service>* (about 5 to 10 minutes; the first run has no build cache).
4. The packages are **private** at first (GitHub's default for a new package). For this learning repository make them public once: your profile, *Packages*, each package, *Package settings*, *Change visibility*. Otherwise a cluster needs an image pull secret.

A **dry run** builds the four images and pushes nothing: Actions, *release*, *Run workflow* (on any branch). Use it after a change of a Dockerfile. It does not check the guard (that needs a tag).

## Look at what was published

```bash
IMG=ghcr.io/dsimonov762/wallpaperhub-java-spring/account
docker buildx imagetools inspect $IMG:0.1.0                              # the manifest, with the attestation manifests
docker buildx imagetools inspect $IMG:0.1.0 --format '{{ json .SBOM }}'        # the packages in the image
docker buildx imagetools inspect $IMG:0.1.0 --format '{{ json .Provenance }}'  # what built it (the commit, the workflow)
```

## Run a published image in the local cluster (kind)

The generic chart of the template takes the image from its values; the generated local values use `wallpaperhub/<service>:local`. To replace one service by a published image, with the cluster up (`make k8s-up-apps`):

```bash
S=account; V=0.1.0
helm upgrade --install $S .template/deploy/helm/service --kube-context kind-wallpaperhub -n wallpaperhub \
  -f .template/deploy/helm/values/apps/$S.yaml \
  --set image.repository=ghcr.io/dsimonov762/wallpaperhub-java-spring/$S --set image.tag=$V --set image.pullPolicy=IfNotPresent
kubectl --context kind-wallpaperhub -n wallpaperhub rollout status deploy/$S
```

The node pulls the image itself (the package must be public), so this also proves that the registry, the tag and the image work together.

## Roll back

Published images are never changed or deleted: a bad release is followed by a new version (`v0.1.1`), not by moving a tag. In the local cluster:

```bash
helm history account --kube-context kind-wallpaperhub -n wallpaperhub     # the revisions of the release
helm rollback account <revision> --kube-context kind-wallpaperhub -n wallpaperhub
```

or `helm upgrade` as above with the previous `V`.

## What is not proven

The workflow and these steps were written without running them (no Docker, no GitHub Actions run of the workflow in my environment): the first real run is the owner's first tag, or a dry run. The template says the same about the first run of C1 on a real cluster. Open for later work: the environments (`deploy/helm/environments`, the template's lane), a deploy job, a signature, image scanning (X1), and the secrets of a real environment (O2).
