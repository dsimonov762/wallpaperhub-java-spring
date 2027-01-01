# Release

The four Java services (account, media, catalog, notification) are published as container images to GitHub's registry by [`.github/workflows/release.yml`](../.github/workflows/release.yml). This is the Java side of the template's WP-C1; the decision D-4 (registry, trigger, deploy) was taken by the owner on 2026-12-29: **GHCR, on version tags, no deploy job**.

| | |
|---|---|
| Images | `ghcr.io/dsimonov762/wallpaperhub-java-spring/<service>` for `account`, `media`, `catalog` and `notification` (the gateway is the template's image and is not published from here) |
| Tags | `X.Y.Z` (the git tag without the `v`) and `sha-<12 characters of the commit>`. Never `latest` (pin rule, ADR 0018 of the template) |
| Version | one version for all four: the repository is released as a whole, a tag `v0.2.0` publishes four images `0.2.0` |
| Attached | an SBOM and a provenance attestation per image (BuildKit, stored in the registry next to the image) |
| Scanned | every image with Trivy before it is pushed: a HIGH or CRITICAL vulnerability with a fix stops the release ([SECURITY-SCANNING.md](SECURITY-SCANNING.md)) |
| Not there | a deploy job, dev/staging/production values, a signature (cosign) |

## Make a release

1. Master is green (`ci / ok`) at the commit you want. The workflow refuses a tag whose commit is not on master or whose `ok` check did not succeed.
2. Tag and push (a plain version, three numbers):

   ```bash
   git fetch origin && git tag v0.1.0 origin/master && git push origin v0.1.0
   ```

3. Actions, workflow *release*: the job *tag is releasable* and then four jobs *image <service>* (about 5 to 10 minutes; the first run has no build cache).
4. Check the visibility of each package (your profile, *Packages*, the package, *Package settings*). The first release here came out public. A private package needs an image pull secret in a cluster; a public one cannot be made private again.

A **dry run** builds the four images and pushes nothing: Actions, *release*, *Run workflow* (GitHub shows the button once the workflow is on `master`; then any branch can be chosen). Use it after a change of a Dockerfile. It does not check the guard (that needs a tag).

## Check the guard

A tag on a commit that is not on `master` must be refused:

```bash
git fetch origin && git switch -c tmp/guard-test origin/master
git commit --allow-empty -m "guard test"
git tag v0.0.1 && git push origin v0.0.1
```

Wait until the run is red with `v0.0.1 is not a commit of master` (deleting the tag earlier can make the checkout fail instead, which tests nothing). Then clean up:

```bash
git push origin :v0.0.1 && git tag -d v0.0.1
git switch master && git branch -D tmp/guard-test
```

## Look at what was published

```bash
docker logout ghcr.io    # so that this also proves that the images are public
for s in account media catalog notification; do
  docker buildx imagetools inspect ghcr.io/dsimonov762/wallpaperhub-java-spring/$s:0.1.0 >/dev/null && echo "ok $s"
done

IMG=ghcr.io/dsimonov762/wallpaperhub-java-spring/account
docker buildx imagetools inspect $IMG:0.1.0                              # the manifest, with the attestation manifests
docker buildx imagetools inspect $IMG:0.1.0 --format '{{ json .SBOM }}'        # the packages in the image
docker buildx imagetools inspect $IMG:0.1.0 --format '{{ json .Provenance }}'  # what built it (the commit, the workflow)
```

## Run a published image in the local cluster (kind)

The generic chart of the template takes the image from its values; the generated local values use `wallpaperhub/<service>:local`. To replace one service by a published image, with the cluster up (`make k8s-up-apps`; stop the Compose gateway and services first, and run `make k8s-net` before the swap, see CHEATSHEET "Release and the local cluster"):

```bash
S=account; V=0.1.0
helm upgrade --install $S .template/deploy/helm/service --kube-context kind-wallpaperhub -n wallpaperhub \
  -f .template/deploy/helm/values/apps/$S.yaml \
  --set image.repository=ghcr.io/dsimonov762/wallpaperhub-java-spring/$S --set image.tag=$V --set image.pullPolicy=IfNotPresent
kubectl --context kind-wallpaperhub -n wallpaperhub rollout status deploy/$S

# the service answers through the gateway (account): 201
curl -i http://localhost:8080/api/v1/registrations -H 'Content-Type: application/json' \
  -d '{"username":"rel1","email":"rel1@example.test","password":"Correct-horse-1","displayName":"R"}'
```

The node pulls the image itself (the package must be public), so this also proves that the registry, the tag and the image work together.

## Roll back

Published images are never changed or deleted: a bad release is followed by a new version (`v0.1.1`), not by moving a tag. In the local cluster:

```bash
helm history account --kube-context kind-wallpaperhub -n wallpaperhub     # the revisions of the release
helm rollback account <revision> --kube-context kind-wallpaperhub -n wallpaperhub
```

or `helm upgrade` as above with the previous `V`. On a new cluster revision 1 is the local image. Finish with `make k8s-down`.

## What is proven, and what is not

Run by the owner on 2026-12-29: the tag `v0.1.0`; the guard refusing a tag outside `master`; `account:0.1.0` from GHCR in kind (registration `201`) and `helm rollback` to the local image. Not run: the other three published images, and the guard refusing a commit whose `ok` check did not succeed. The template says of its own C1 that the first run on a real cluster is still to come. Open for later work: the environments (`deploy/helm/environments`, the template's lane), a deploy job, a signature, and the secrets of a real environment (O2).
