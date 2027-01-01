# Cheat sheet

The commands of every day. `make help` lists the same with one line each; targets that are not in this repository are the template's.

## Build and test

| What | Command |
|---|---|
| compile and run all unit tests | `make build` (`./mvnw verify`) |
| unit tests only | `make test` |
| jars without tests | `make package` |
| one module, with what it needs | `./mvnw -pl account -am verify` |
| (the database test `UserPersistenceTest` starts PostgreSQL with Docker; without Docker it is skipped) | |
| one test class | `./mvnw -pl platform -Dtest=PlatformRequestFilterTest test` |
| format the code | `make fmt` (Spotless, palantir-java-format); `make build` fails on unformatted code |
| build without the formatting check | `./mvnw verify -Dspotless.check.skip=true` (only to look at a test while you work; CI checks it) |

## Code quality

- **Spotless** (`make fmt`) formats Java: palantir-java-format, 4 spaces, 120 columns, unused imports removed. Run it before you commit; the IDE can use the same formatter (IntelliJ: the "palantir-java-format" plugin).
- **Error Prone** runs inside every compilation (main and test code). A message "[CheckName] ..." with `error:` fails the build, `warning:` is only printed; the link in the message explains the check. If it is a false positive: `@SuppressWarnings("CheckName")` on the smallest element, with a comment saying why.
- Both need the `add-exports` options of `.mvn/jvm.config`; they apply to Maven started through `./mvnw`. In the IDE, if its own Maven runs the build, give it the same options (IntelliJ: Settings, Build Tools, Maven, Runner, VM options, or let it use the wrapper).

## Run a service in Docker and check it

```
make env                                   # once
make up-obs                                # infrastructure and observability (about 6.5 GB); `make up` is the same without it (about 5 GB)
make seed                                  # once per `make up`: the development users (alice, admin, ...); GET /users/me needs alice's row
make run SVC=account                       # build the image, start it, wait for /health/ready
make conformance SVC=account ARGS="--lifecycle"     # `--no-telemetry` when only `make up` is running
make down
```

After a code change: `make run SVC=account` again (it rebuilds). Logs: `docker logs -f wallpaperhub-account-1`.
Telemetry: Grafana at <http://localhost:3000> (Explore: Tempo, Loki, Prometheus); the checks T1-T3 look for the request of the conformance run in all three.

## Failure injection (chaos)

```
make up-obs && make seed                   # infrastructure and the development users, if not running yet
make up-chaos                              # the real account, media, catalog and notification and the gateway behind Toxiproxy
make chaos-run S=redis-down                # also: postgres-down, keycloak-down, account-down, account-slow, elasticsearch-down, mongo-down, ... (make chaos-list; what notification should show: "Notification: chaos, load and the system flows (N5c)")
make run SVC=catalog                       # catalog (or account, media) with direct connections again
```

This repository has its own `up-chaos`: the template's starts all four services and cannot build notification, which is not here. See `docs/CHAOS.md` of the template for the scenarios.

## Run a service in the IDE (host mode)

1. `make up-obs` (or `make up`), then `make host SVC=account`: the template stops the container of the service and prints how to start it yourself (`scripts/host-info.sh`; the environment is `infra/host/account.env` of the template, which already points `OTEL_EXPORTER_OTLP_ENDPOINT` at `localhost:4317`).
2. Start `account`'s application class in the IDE with that environment.
3. With telemetry: `make otel-agent` once, then add the VM option it prints: `-javaagent:<repository>/target/otel/opentelemetry-javaagent.jar`. Without the agent the service runs the same and exports nothing; `OTEL_SDK_DISABLED=true` makes that explicit.
4. Back to the container: `make unhost SVC=account`.

## Telemetry in one paragraph

The OpenTelemetry Java agent is started by `docker/entrypoint.sh` (`-javaagent`) and configured only by the `OTEL_*` variables of the contract. It creates the server span of each request (continuing `traceparent`), client spans, and the HTTP metric `http.server.request.duration`, and exports logs, traces and metrics over gRPC to Alloy. Code that needs the current ids reads `Span.current()` (`opentelemetry-api`, already in `platform`); `PlatformRequestFilter` does that once per request and puts `trace_id` and `span_id` into the log's MDC and into `problem+json`. Custom spans or metrics: use the API (`GlobalOpenTelemetry`), not the SDK. Version of the agent: `opentelemetry-javaagent.version` in the root `pom.xml`.

## gRPC

The `AccountService` of `contracts/proto/account/v1` listens on 9090 in the container (9101 on the host). Every call needs the token of a service account (role `internal`); server reflection is on, so `grpcurl` needs no `.proto`:

```
TOKEN=$(.template/scripts/token.sh --client catalog-svc)
grpcurl -plaintext -H "authorization: Bearer $TOKEN" localhost:9101 list
grpcurl -plaintext -H "authorization: Bearer $TOKEN" -d '{"id":"<uuid>"}' localhost:9101 wallpaperhub.account.v1.AccountService/GetUser
```

A user's token (`scripts/token.sh alice`) is answered with `PERMISSION_DENIED`, no token with `UNAUTHENTICATED`. The classes are generated from `contracts/proto` by `protobuf-maven-plugin` into `account/target/generated-sources/protobuf`; there is no copy of the `.proto` under `src/`.

## Registration

Needs Keycloak, PostgreSQL and Kafka (`make up-obs`; `make run SVC=account`). The realm's password policy is length 8 and not the username.

```
curl -s -X POST localhost:8101/api/v1/registrations -H 'content-type: application/json' \
  -d '{"username":"dora","email":"dora@example.test","password":"Correct-horse-1","displayName":"Dora"}' | jq
PASSWORD=Correct-horse-1 .template/scripts/token.sh --decode dora     # signs in with the new account
```

With an `Idempotency-Key` the second call is safe:

```bash
KEY=$(uuidgen)
for i in 1 2; do curl -si -X POST localhost:8101/api/v1/registrations -H 'content-type: application/json' -H "Idempotency-Key: $KEY" \
  -d '{"username":"fred","email":"fred@example.test","password":"Correct-horse-1","displayName":"Fred"}' | head -1; done   # 201 twice, one user (same id in both bodies)
curl -si -X POST localhost:8101/api/v1/registrations -H 'content-type: application/json' -H "Idempotency-Key: $KEY" \
  -d '{"username":"gina","email":"gina@example.test","password":"Correct-horse-1","displayName":"Gina"}' | head -1             # 409 idempotency.key-reused
docker exec wallpaperhub-redis-1 redis-cli ttl "idem:account:anon:$KEY"   # about 86400
```

Without the header the same request again is `409 user.username-taken`; the same address with another name is `409 user.email-taken`. The event: `account.user.registered.v1` in the Kafka UI. With Keycloak stopped (`docker compose stop keycloak`) the answer is `503` within 4 s, then at once while the breaker is open (10 s). `docker compose logs account` never shows the password or the secret.

## Tokens

`/auth/refresh` and `/auth/logout` are educational: normally the client talks to Keycloak directly. They need a refresh token of a public client (`e2e-tests` here):

```
TOKENS=$(PASSWORD=Correct-horse-1 .template/scripts/token.sh --json dora)
RT=$(echo "$TOKENS" | jq -r .refresh_token)
curl -s -X POST localhost:8101/api/v1/auth/refresh -H 'content-type: application/json' -d "{\"refreshToken\":\"$RT\"}" | jq 'del(.accessToken, .refreshToken)'
curl -s -o /dev/null -w '%{http_code}\n' -X POST localhost:8101/api/v1/auth/logout -H 'content-type: application/json' -d "{\"refreshToken\":\"$RT\"}"
```

The first refresh gives new tokens, the logout is `204`, and the old refresh token is `401 auth.refresh-token-invalid` afterwards (the same goes for a token that is not a refresh token, for instance the access token). Deleting an account (`DELETE /api/v1/users/{id}`) disables the user in Keycloak: signing in with the same password fails afterwards (`token.sh` says so), and with Keycloak stopped the delete is `503` and the user is still there.

## Avatar and banner

Upload a picture to media-service, wait until it is `READY`, then link it. media-service applies the owner check with the same token. (An uploaded asset is `PROCESSING` for a moment until the pipeline of WP-S2 increment 3a has made its variants; account accepts `PROCESSING` assets but stores no URL for them, so PUT again once it is `READY`. The Prism mock of media answers every id with a `WALLPAPER` asset, which gives 409 `media.asset-purpose-mismatch`, so run the real one: `make run SVC=media`.)

```
TOKEN=$(.template/scripts/token.sh alice)
ID=$(curl -s -X POST localhost:8102/api/v1/media -H "authorization: Bearer $TOKEN" -F purpose=AVATAR -F file=@avatar.png | jq -r .assetId)
curl -s localhost:8102/api/v1/media/$ID -H "authorization: Bearer $TOKEN" | jq '{status, variants: [.variants[].url]}'
curl -s -X PUT localhost:8101/api/v1/users/me/avatar -H "authorization: Bearer $TOKEN" -H 'content-type: application/json' -d "{\"assetId\":\"$ID\"}" | jq '{avatarAssetId, avatarUrl}'
```

`avatarUrl` is the largest variant. It is `null` when the asset was still `PROCESSING` at the time of the call; account then fills it in by itself when media publishes `media.asset.processed.v1` (a second or two; no second `PUT` needed). To watch it: link the asset right after the upload, then `curl -s localhost:8101/api/v1/users/me -H "authorization: Bearer $TOKEN" | jq .avatarUrl` a few times (`null`, then the URL), and `select action from audit_log where action = 'AVATAR_PROCESSED'` in the account database (no actor). A picture that the pipeline rejects after accepting the upload (one below media's minimum size for an avatar: `TOO_SMALL`) unlinks itself, if it is linked before the rejection arrives: `avatarAssetId` goes back to `null`. An asset of somebody else is 403 `media.asset-not-owned`, an unknown one 404, a banner picture for the avatar 409 `media.asset-purpose-mismatch`; with media-service stopped the answer is 503 within a few seconds and nothing changes. The `profile-updated` event of an avatar change is in `outbox_event` (next section); a banner change writes none.

## Retention: the purge of deleted users and the outbox cleanup

Two daily jobs of account (README 11), each under a Redis lock (`lock:purge-users`, `lock:outbox-cleanup`), the first run 5 minutes after the start. The purge removes a user for good **30 days** after the soft delete: the Keycloak user first, then the row; the audit rows of that user stay but lose their `before`/`after`, and a `USER_PURGED` row without actor is added. The cleanup removes published outbox rows older than 7 days (rows that wait for Kafka are never removed). To try it without waiting, run account in host mode with a short interval (`make host SVC=account`, then start it with these in its environment, next to `infra/host/account.env`):

```
ACCOUNT_RETENTION_INTERVAL=PT15S ACCOUNT_RETENTION_INITIAL_DELAY=PT5S
```

```
TOKEN=$(PASSWORD=Correct-horse-1 .template/scripts/token.sh --no-cache erin)    # register erin first (Registration above)
ID=$(curl -s localhost:8101/api/v1/users/me -H "authorization: Bearer $TOKEN" | jq -r .id)
curl -s -o /dev/null -w '%{http_code}\n' -X DELETE localhost:8101/api/v1/users/$ID -H "authorization: Bearer $TOKEN"
sleep 2    # the relay publishes the delete's event; the next line must not backdate it too early
docker exec wallpaperhub-postgres-account-1 psql -U account -d account -c "update users set deleted_at = now() - interval '31 days' where id = '$ID'"
docker exec wallpaperhub-postgres-account-1 psql -U account -d account -c "update outbox_event set published_at = now() - interval '8 days' where published_at is not null"
sleep 20
docker exec wallpaperhub-postgres-account-1 psql -U account -d account -c "select count(*) from users where id = '$ID'" -c "select action, actor_id, before, after from audit_log where entity_id = '$ID' order by id" -c "select count(*) from outbox_event where published_at is not null"
```

Expected: the user is gone (`0`), its audit rows have `before` and `after` empty and the last one is `USER_PURGED` with no actor, and no published outbox row is older than 7 days (the count of published rows is `0`). In Keycloak (<http://localhost:8180>, realm `wallpaperhub`) the user is gone too, so the name `erin` can be registered again. The log says `purge of deleted users: 1 removed, 0 failed` and `outbox cleanup: N published rows removed`. With Keycloak stopped the purge leaves the row (`could not be purged, the next run tries again`).

## Account metrics

With `make up-obs` and account running (`make run SVC=account`), open Grafana, Explore, Prometheus (<http://localhost:3000>) and type the queries in **Code** mode (see "Metrics" under Media). The outbox gauges were there before; these three are new:

```
cache_hit_ratio{job="account-service"}                          # cache="user", 0 to 1; there is no point before the first read
circuit_breaker_state{job="account-service"}                    # name="keycloak" and name="media": 0 closed, 1 half open, 2 open
kafka_consumer_lag{group="account"}                             # media.asset.processed.v1 and .rejected.v1 and their .retry.1 / .retry.2 topics
```

To see them move: read one profile twice (`curl -s localhost:8101/api/v1/users/me -H "authorization: Bearer $TOKEN"`, a miss and then hits, so the ratio goes above 0 and towards 1 with more reads; after `docker compose stop redis` every read is a miss and the ratio falls); `docker compose stop keycloak`, try to register or sign in a few times (five failures in a row open it): `circuit_breaker_state{name="keycloak"}` is `2`, goes to `1` after 10 s and to `0` when Keycloak answers again; stop the media container (`docker ps` shows its name) and link an avatar five times (`PUT /api/v1/users/me/avatar`, see "Avatar and banner") for the same effect on `name="media"`. Metrics reach Prometheus every 10 s or so, so wait a little. The lag of the consumer is `0` while it is idle.

## Media

The read side of media-service (WP-S2 increment 1) answers from the seeded database; `make seed` puts alice's avatar, banner and wallpapers there (ids in `.template/seed/out/manifest.json`). Port 8102 on the host, 8080 in the container.

```
make run SVC=media
TOKEN=$(.template/scripts/token.sh alice)
curl -si localhost:8102/api/v1/media -H "authorization: Bearer $TOKEN" | head -30
curl -si localhost:8102/api/v1/media/ast_01KWP0WGR0BVNKE6VGBVQBM5GG -H "authorization: Bearer $TOKEN"
curl -s 'localhost:8102/api/v1/media?purpose=AVATAR&sort=createdAt,asc' -H "authorization: Bearer $TOKEN" | jq '.items[].id'
```

An asset of somebody else is 403 `media.asset-not-owned`; a service token (`.template/scripts/token.sh --client catalog-svc`) has the role `internal` and may read any asset. The variant URLs point into the public bucket (`S3_PUBLIC_BASE_URL`); the s3 seed job uploads the files. Upload a picture (the file type is decided from its content; a text file named `.png` is a 415):

```
curl -si -X POST localhost:8102/api/v1/media -H "authorization: Bearer $TOKEN" -F purpose=AVATAR -F file=@avatar.png
```

The answer is `202` with `Location` and `{assetId, status: PROCESSING}`. The original is in the private bucket (Silo console `http://localhost:9001`, user and password `S3_ROOT_USER` and `S3_ROOT_PASSWORD` of `.env`, bucket `wallpaperhub-originals`). The asset is `PROCESSING` until the pipeline has run (see "The pipeline" below). With the storage stopped (`docker stop wallpaperhub-s3-1`) an upload is a 503 and reads keep working.

The pipeline (WP-S2 increment 3a): an upload becomes `READY` within a few seconds, with variants, a blurhash and a palette; a picture that cannot be used becomes `REJECTED` with a reason.

```
# a 4K picture; without ImageMagick, any picture of at least 1920x1080 will do
ID=$(curl -s -X POST localhost:8102/api/v1/media -H "authorization: Bearer $TOKEN" -F purpose=WALLPAPER -F file=@wallpaper.png | jq -r .assetId)
sleep 5; curl -s localhost:8102/api/v1/media/$ID -H "authorization: Bearer $TOKEN" | jq '{status, width, height, blurhash, palette, variants: [.variants[] | {kind, width, height, url}]}'
# the variants are public, the original is not
curl -s -o /dev/null -w '%{http_code} %{content_type}\n' "$(curl -s localhost:8102/api/v1/media/$ID -H "authorization: Bearer $TOKEN" | jq -r '.variants[] | select(.kind=="THUMBNAIL") | .url')"
# a small one, and the same one twice (wallpapers only)
curl -s -X POST localhost:8102/api/v1/media -H "authorization: Bearer $TOKEN" -F purpose=WALLPAPER -F file=@small.png   # then GET: REJECTED, rejectReason TOO_SMALL
curl -s -X POST localhost:8102/api/v1/media -H "authorization: Bearer $TOKEN" -F purpose=WALLPAPER -F file=@wallpaper.png   # then GET: REJECTED, DUPLICATE
docker exec wallpaperhub-redis-1 redis-cli llen queue:media:process      # jobs waiting
docker exec wallpaperhub-redis-1 redis-cli lrange queue:media:dead 0 -1  # jobs that failed for good
```

Events (WP-S2 increment 4a): when an asset becomes `READY` media publishes `media.asset.processed.v1`, when it is `REJECTED` `media.asset.rejected.v1` (key = the asset id). Start the Kafka UI with `make up-tools T=kafka-ui` (it prints the link; messages are decoded through the Schema Registry), upload a picture as above and open the topic: the processed event has `assetId`, `ownerId`, `purpose`, `width`, `height`, `blurhash`, `palette` and the `variants` with their URLs; a tiny picture gives the rejected event with `reasonCode` `TOO_SMALL`. When Kafka is away the event waits in Redis and is published within seconds of its return:

```
docker compose -f .template/infra/docker-compose.yml stop kafka     # or however you stopped it: make down-obs is too much
# upload a picture, wait for READY (GET /media/{id}), then
docker exec wallpaperhub-redis-1 redis-cli lrange queue:media:events 0 -1   # the asset id and the attempt: ast_...|1
# start Kafka again: within ~5 s the list is empty and the event is on the topic
docker exec wallpaperhub-redis-1 redis-cli lrange queue:media:events-dead 0 -1   # events given up after ~10 minutes
```

Load test (WP-S2 increment 5c): the template's `make up-load` builds services that are not in this repository, so use this repository's one. With `make up-obs` (or `make up`) running, and Docker Desktop with enough memory (media 640 MiB or your own limit, account, catalog, gateway, one mock, the infrastructure):

```
make seed                  # the users of the journeys
make load-data N=200       # 200 unique 1920x1080 pictures for the uploads profile (loadtest/.data/uploads/); again before EVERY run: a picture already uploaded is rejected as DUPLICATE
make up-load               # account, media, catalog and notification (real), the gateway with raised limits
make load-smoke            # every journey once: does the harness work? (the collections journey needs C7d; before it, its two requests got 404 and checks and http_req_failed were red)
make load-run P=uploads    # 0.5 uploads/s for 2 minutes; passes when upload_to_ready p95 < 20 s, none rejected or timed out
docker stats --no-stream   # in another terminal during the run: the MEM USAGE of media against its limit
```

Slow machine: `BUDGET_SCALE=2 make load-run P=uploads`. Back to the production limits of the gateway: `make run SVC=account`. After the run, the p95 of `image_processing_seconds` (see "Metrics") and the `upload_to_ready` line of k6 are the two numbers to send back.

Metrics (WP-S2 increment 5a): with `make up-obs` running, upload a picture or two (CHEATSHEET, "Media") and open Grafana, Explore, Prometheus (<http://localhost:3000>). The queries below are typed in **Code** mode (the switch at the top right of the query box, next to Builder); in Builder mode the "Metric" box takes a metric name only, so a whole expression typed there finds nothing and the graph says "No data". Run with Shift+Enter.

```
uploads_total                                   # purpose, status: accepted / rejected (a counter: it only grows)
sum by (purpose, status) (increase(uploads_total[5m]))                  # uploads per purpose and outcome in the last 5 minutes
histogram_quantile(0.95, sum by (le) (rate(image_processing_seconds_bucket[5m])))     # p95 of the processing time, in seconds
queue_depth                                     # queue: process (pictures waiting) / events (events that Kafka has not taken)
outbox_pending{job="media-service"}             # the events that Kafka has not taken; account-service has the same name (its outbox table), so filter the job
kafka_consumer_lag                              # group media, the topic of user deletions and its retry topics (.retry.1, .retry.2)
```

The processing time, more closely:

```
# did anything get processed? (a histogram exists after the first processed picture)
sum by (result) (increase(image_processing_seconds_count[5m]))
# only the finished pictures: a rejected one ends fast (TOO_SMALL, DUPLICATE) and pulls the percentile down
histogram_quantile(0.95, sum by (le) (rate(image_processing_seconds_bucket{result="ready"}[5m])))
# the median is steadier than p95 when there are only a few pictures
histogram_quantile(0.5, sum by (le) (rate(image_processing_seconds_bucket{result="ready"}[5m])))
# the average
sum(rate(image_processing_seconds_sum[5m])) / sum(rate(image_processing_seconds_count[5m]))
```

- **What the p95 query does:** `rate(..._bucket[5m])` is the per-second rate of each bucket (`le` = "took at most that many seconds"), `sum by (le)` adds instances and results together and keeps the boundary, `histogram_quantile(0.95, ...)` estimates the time that 95 % of the pictures beat. The buckets are 0.1 to 300 s, so the value is interpolated inside a bucket: 49 means "between 30 and 60 s", not a measured 49. With a few pictures p95 is the slowest one or two.
- **The time includes the wait in the queue** (from the upload to the end of the processing), so a burst of uploads lengthens it for the pictures at the end.
- **"No data" or `NaN`** with a correct query: the 5-minute window holds no processed picture (every bucket rate is 0, and 0/0 is `NaN`). Upload again, set the time range so that it covers the uploads, or use a longer window (`[15m]`). In a dashboard use `$__rate_interval` instead of `[5m]` (the template's Business dashboard does); in Explore it may not be known, then use a fixed window.
- **A counter starts at its first increment:** `rate()` and `increase()` do not count the step from "no series" to 1, so the first upload after a start can seem missing in `increase(uploads_total[...])`. `uploads_total` itself shows it.
- **Several `instance` labels** for one metric (`outbox_pending`, `queue_depth`, ...): after a restart the service has a new `instance`; the old series stays in the graph for the time range and leaves the Raw table after a few minutes. It is not a second service.
- **Short spikes to 1** in `queue_depth` (`process`, `events`), `outbox_pending` and `kafka_consumer_lag` (a retry topic) right after an upload, an event or a deleted user are normal: the item waits for a worker, for Kafka or for the 5 s / 30 s of the retry topics and is gone at the next collection. A value that stays above 0 is the thing to look at.
- `outbox_pending{job="media-service"}` is the same list as `queue_depth{queue="events"}`: media has no outbox table, and the dashboard's "outbox" panel looks for this name. `outbox_oldest_age_seconds` is not reported by media.

The Business dashboard has the media panels (uploads/s, acceptance, processing time). Metrics are pushed every few seconds, so allow a moment. Without `make up-obs` (or without the agent) nothing is exported and nothing fails.

Audit (WP-S2 increment 4c): the database writes a row to `audit_log` for every change of an asset (the trigger of the template's `V2__audit.sql`). After an upload and its processing (and, if you like, a `DELETE`):

```
docker exec wallpaperhub-postgres-media-1 psql -U media -d media -c "select id, actor_id, action, entity_id, trace_id, created_at from audit_log order by id desc limit 10"
```

An upload shows `ASSET_CREATED` with your user id as `actor_id` and the request's `trace_id` (paste it into Tempo); `ASSET_READY` or `ASSET_REJECTED` come from the pipeline and have no actor. `before` and `after` hold the changed columns. The seed's assets have `ASSET_CREATED` rows with no actor.

Events in (WP-S2 increment 4b): when account deletes a user, the relay publishes `account.user.deleted.v1` and media removes every asset of that user (objects and rows). Upload a picture as that user, wait for `READY`, delete the user (`DELETE /api/v1/users/{id}` of account, with the user's own token), and within a few seconds `GET /api/v1/media` of media for that user is empty and the objects are gone from Silo. The consumer's log says how many assets it removed. When something fails the record moves on:

```
# the topics of one event: the base topic, then .retry.1 (after 5 s), .retry.2 (after 30 s), then .dlq (open them in the Kafka UI)
docker exec wallpaperhub-redis-1 redis-cli --scan --pattern "dedup:media:*"   # one key per handled event, 7 days
# to see a retry: stop Silo (the storage), delete a user who has assets, start Silo again within a minute
```

A record in `.dlq` carries the headers `source-topic`, `error` and `consumer-group` (the service that gave up; each service that reads the topic has its own record); an event that is not valid Avro of a registered schema goes there straight away.

Orphan objects (WP-S2 increment 3b): an hourly job removes objects that no row points to. It only touches objects older than an hour whose key looks like `{avatar|banner|wallpaper}/{yyyy}/{mm}/ast_{26 characters}/{name}.{ext}`, so the quick check is the unit test `OrphanObjectsJobTest`. To see the job at work in the stack, upload a file the service did not write under `wallpaper/2026/12/ast_00000000000000000000000000/original.png` (Silo console, bucket `wallpaperhub-originals`), leave the service running, and after the first run that happens more than an hour later (runs are 10 minutes after the start and then hourly) the file is gone and the log says `orphan objects: 1 found, 1 removed`. Objects with another key layout are never removed.

Idempotent upload, a presigned URL for the private original, and delete (WP-S2 increment 2b):

```
KEY=$(uuidgen)
curl -si -X POST localhost:8102/api/v1/media -H "authorization: Bearer $TOKEN" -H "Idempotency-Key: $KEY" -F purpose=AVATAR -F file=@avatar.png   # 202
curl -si -X POST localhost:8102/api/v1/media -H "authorization: Bearer $TOKEN" -H "Idempotency-Key: $KEY" -F purpose=AVATAR -F file=@avatar.png   # the same 202, no second asset
curl -si -X POST localhost:8102/api/v1/media -H "authorization: Bearer $TOKEN" -H "Idempotency-Key: $KEY" -F purpose=BANNER -F file=@avatar.png   # 409 idempotency.key-reused
docker exec wallpaperhub-redis-1 redis-cli --scan --pattern "idem:media:*"   # then: redis-cli hgetall <that key>
ID=ast_...   # the assetId of the answer
URL=$(curl -s "localhost:8102/api/v1/media/$ID/url?expiresIn=120" -H "authorization: Bearer $TOKEN" | jq -r .url); curl -s -o /dev/null -w '%{http_code}\n' "$URL"
curl -si -X DELETE localhost:8102/api/v1/media/$ID -H "authorization: Bearer $TOKEN"   # 204, the objects are gone from Silo
```

The key is 1 to 64 characters of `A-Za-z0-9_-` and is kept for 24 hours. The presigned URL is signed for the public address (`S3_PUBLIC_BASE_URL`), so a browser on the host can open it; `variant=AVATAR_512` (any variant the asset has) points into the public bucket instead. Only the owner may ask for a URL or delete.

## Outbox and Kafka

The relay publishes the rows of `outbox_event` as Avro (Confluent wire format) to the topic of each row. Change a display name, then look:

```
TOKEN=$(.template/scripts/token.sh alice)
curl -s -X PATCH localhost:8101/api/v1/users/me -H "authorization: Bearer $TOKEN" -H 'content-type: application/json' -d '{"displayName":"Alice B."}'
docker exec wallpaperhub-postgres-account-1 psql -U account -d account -c "select id, event_type, published_at, attempts, last_error from outbox_event order by id desc limit 5"
docker exec wallpaperhub-schema-registry-1 kafka-avro-console-consumer --bootstrap-server kafka:29092 --topic account.user.profile-updated.v1 --from-beginning --property schema.registry.url=http://localhost:8081 --timeout-ms 5000
```

`published_at` is set within a second. `last_error` explains a row that stays (a broker that is down, a payload that does not fit the schema). The three metrics: `outbox_pending`, `outbox_oldest_age_seconds`, `outbox_publish_failures_total` (Grafana, Explore, Prometheus). `OUTBOX_RELAY_ENABLED=false` stops publishing and the service no longer waits for Kafka. The container names above are the template's; `docker ps` shows the real ones. Kafka UI (`make up-tools T=kafka-ui`) shows the topics too.

## Dead letters: list and replay

An event that a consumer cannot handle goes through `<topic>.retry.1` (5 s), `.retry.2` (30 s) and then to `<topic>.dlq`; a record that is wrong for good goes to `.dlq` at once. Once the cause is fixed (a service was down for an hour, a bug was rolled back), `DlqReplay` of `platform` hands chosen dead letters back to `<topic>.retry.1`. Only the group that failed reads them again (the `consumer-group` header stays); the others skip them.

```bash
# list: nothing is sent (the group that read the topic runs it: account, media, catalog or notification)
make dlq-replay SVC=notification ARGS="--topic account.user.registered.v1"
# narrow it: --group notification, --event-id <id>, --since 2026-12-28T09:00:00Z, --limit 20 (the oldest first, default 100)
make dlq-replay SVC=notification ARGS="--topic account.user.registered.v1 --group notification --since 2026-12-28T09:00:00Z"
# replay what was listed
make dlq-replay SVC=notification ARGS="--topic account.user.registered.v1 --group notification --replay"
```

The list shows `partition:offset time event-id=... group=... from=... error=...` (never the payload). A replayed record has the headers `replayed-from` (`<topic>.dlq@partition:offset`) and `replayed-at`; `retry-after` is removed. Exit code 0 done, 1 failed (it prints how many records were sent before), 2 wrong arguments.

- The `.dlq` topic is not emptied (Kafka cannot delete single records). Replaying a record twice is harmless for the consumers (they dedupe on `event-id`), but a record that fails again lands in `.dlq` again as a new record: list with `--since` after a replay to see only the new ones.
- A mail that gave up is not an event: it is on `queue:email:dead` and has its own script (`requeue-dead-mail.lua`, in "E-mail durability and metrics").
- Try it: stop the notification Redis (`docker stop wallpaperhub-redis-notification-1`), register a user, wait about 40 s (the event fails at every hop), `make dlq-replay SVC=notification ARGS="--topic account.user.registered.v1"` lists it, start Redis, wait until the service has recovered, add `--replay`, and look for `entry ... (WELCOME)` in the log of notification (it can take half a minute).
- A replayed record starts at `.retry.1`, so it has two attempts before it is back in `.dlq`: replay only when the cause is really gone.
- `make run` again recreates the container and drops its log: read the log first.

## Release and the local cluster

Releasing, looking at a published image and running it in kind are in [RELEASE.md](RELEASE.md). The two targets used there come from the template (this `Makefile` forwards what it does not define) and need `kind`, `kubectl` and `helm` (`make doctor`):

```bash
docker compose -p wallpaperhub stop gateway account media catalog notification   # the cluster's gateway takes port 8080
make k8s-up-apps   # make up, build the images, create the kind cluster, install the gateway and the four services
make k8s-net       # a probe pod connects to Keycloak, Redis, postgres-account, Kafka and Mongo by name
make k8s-down      # delete the cluster; the infrastructure in Compose keeps running (make down stops it)
```

`make k8s-net` checks the databases and Kafka only while `account` runs the local image: run it before swapping in a published one. The warning `couldn't attach to pod/k8s-probe` is harmless (the probe had already finished).

## Exercises: outbox against direct publish, and schema evolution

Two exercises of the template (README 4.3 and 5.6) that you run by hand on the stack; nothing here changes a file. Write what you saw into [STATUS](STATUS.md) (one line per exercise) so that the next reader knows they were done.

### 1. Kafka down: the outbox of account against the direct publish of catalog

Account writes an event in the same transaction as the change and a relay sends it; catalog sends it after the commit and, if Kafka does not answer, drops it (README 4.3, "Deliberate contrast"). Needs the stack with account and catalog (`make up-apps`, `make seed`):

```bash
TOKEN=$(.template/scripts/token.sh alice); MOD=$(.template/scripts/token.sh mod)
ID=$(curl -s 'localhost:8103/api/v1/wallpapers?size=1' -H "authorization: Bearer $TOKEN" | jq -r '.items[0].id')
count() { docker exec wallpaperhub-schema-registry-1 kafka-avro-console-consumer --bootstrap-server kafka:29092 --topic "$1" --from-beginning --property schema.registry.url=http://localhost:8081 --timeout-ms 8000 2>/dev/null | grep -c '^{'; }   # records only: the tool prints its own log lines too
A=$(count account.user.profile-updated.v1); C=$(count catalog.wallpaper.moderated.v1); echo "before: account $A, catalog $C"

docker stop wallpaperhub-kafka-1
# account: the change is saved, the event waits in the table
curl -s -o /dev/null -w '%{http_code}\n' -X PATCH localhost:8101/api/v1/users/me -H "authorization: Bearer $TOKEN" -H 'content-type: application/json' -d "{\"displayName\":\"Alice $(date +%H%M%S)\"}"        # 200
docker exec wallpaperhub-postgres-account-1 psql -U account -d account -c "select id, event_type, published_at, attempts, last_error from outbox_event order by id desc limit 2"   # published_at empty; attempts can stay 0 while the producer keeps trying (up to 45 s)
# catalog: the change is saved and answered at once; the event is dropped in the background after at most the 5 s send timeout
curl -s -o /dev/null -w '%{http_code}\n' -X POST localhost:8103/api/v1/wallpapers/$ID/moderation -H "authorization: Bearer $MOD" -H 'content-type: application/json' -d '{"decision":"REMOVED","reason":"exercise"}'   # 200
curl -s -o /dev/null -w '%{http_code}\n' -X POST localhost:8103/api/v1/wallpapers/$ID/moderation -H "authorization: Bearer $MOD" -H 'content-type: application/json' -d '{"decision":"APPROVED"}'                      # 200, PUBLISHED again
sleep 15    # both sends must have given up before Kafka is back, or the event may still get through
docker logs wallpaperhub-catalog-1 2>&1 | grep -i 'is lost' | tail -2

docker start wallpaperhub-kafka-1
until [ "$(docker inspect -f '{{.State.Health.Status}}' wallpaperhub-kafka-1)" = healthy ]; do sleep 2; done
sleep 40    # the relay of account backs off up to 30 s between attempts
docker exec wallpaperhub-postgres-account-1 psql -U account -d account -c "select id, event_type, published_at, attempts from outbox_event order by id desc limit 2"   # published_at is set now
echo "after: account $(count account.user.profile-updated.v1) (was $A), catalog $(count catalog.wallpaper.moderated.v1) (was $C)"
```

Expected: account is at least one higher than before (the event came when Kafka did; it can be there twice with the same `eventId`, because the outbox delivers at least once and consumers have to allow for that), catalog the same as before (two changes, no events, and nothing sends them later). The consequence: with notification running, the author of that wallpaper gets no `WALLPAPER_MODERATED` entry for those two changes. Media sits between the two: it keeps what Kafka did not take in a Redis queue and sends it later (`queue_depth{queue="events"}`, `outbox_pending{job="media-service"}`); an upload while Kafka is down shows it (not tried yet).

### 2. Schema evolution: what the registry accepts

The registry has `BACKWARD` compatibility (README 5.6) and the subject of a topic is `<topic>-value`. **Test** a change against the registry without registering it:

```bash
R=http://localhost:8081; S=account.user.profile-updated.v1-value; H='content-type: application/vnd.schemaregistry.v1+json'
curl -s $R/config | jq .                                   # {"compatibilityLevel":"BACKWARD"}
curl -s $R/subjects/$S/versions/latest | jq -r .schema > /tmp/profile-updated.avsc
check() { jq -c "$1" /tmp/profile-updated.avsc | jq -Rs '{schema: .}' | curl -s -X POST $R/compatibility/subjects/$S/versions/latest -H "$H" -d @-; echo; }
check '.fields += [{"name":"marketingConsent","type":["null","boolean"],"default":null}]'   # {"is_compatible":true}   optional, with a default
check '.fields += [{"name":"marketingConsent","type":"boolean"}]'                           # {"is_compatible":false}  required, no default
```

Nothing is registered by this. The real change is made in the template (`contracts/avro/*.avsc` here is a copy and never edited): an additive field with a default, a new tag, then `.template-version` moves, and the `schema-registry-init` job registers version 2; the breaking one makes that job fail with the registry's 409 (and `make contracts-breaking` of the template refuses it earlier).

## Catalog

The read side of catalog-service (WP-S3 increment C1) answers from MongoDB; `make seed` loads the development wallpapers (`.template/seed/CATALOG.md`). Port 8103 on the host, 8080 in the container.

```
make run SVC=catalog
TOKEN=$(.template/scripts/token.sh alice)
curl -s 'localhost:8103/api/v1/wallpapers?size=3' -H "authorization: Bearer $TOKEN" | jq '{totalItems, totalPages, titles: [.items[].title]}'
curl -s 'localhost:8103/api/v1/wallpapers?category=NATURE&sort=favoriteCount,desc' -H "authorization: Bearer $TOKEN" | jq '.items[] | {id, favoriteCount, favoritedByMe}'
curl -s 'localhost:8103/api/v1/wallpapers?tag=forest&tag=fog&minWidth=3000' -H "authorization: Bearer $TOKEN" | jq '.items | length'
ID=$(curl -s 'localhost:8103/api/v1/wallpapers?size=1' -H "authorization: Bearer $TOKEN" | jq -r '.items[0].id')
curl -si localhost:8103/api/v1/wallpapers/$ID -H "authorization: Bearer $TOKEN" | head -12      # ETag is the version
```

Only `PUBLISHED` wallpapers are listed. `size=101` is `400 pagination.size-too-large`, `sort=title,asc` is `400 pagination.sort-not-allowed`, `category=PLANTS` and `minWidth=0` are named in `errors`. A wallpaper that is not published is a `404` for everybody except its author and a moderator (`.template/scripts/token.sh mod`). With a property that the body does not have (`"foo":1`) it is `400` and `errors[0]` is `{"field":"foo","code":"UnknownProperty",...}`; the same holds for every JSON body of account (`PATCH /users/me` with `"admin":true`). Stop MongoDB (`docker stop wallpaperhub-mongo-1`) and the list is `503 upstream.unavailable` and `/health/ready` on 8193 is `DOWN`; start it again and both recover. The container names are the template's; `docker ps` shows the real ones.

Create a wallpaper (WP-S3 C2a; needs `make run SVC=media`, `make run SVC=account` and their dependencies, and a picture):

```
TOKEN=$(.template/scripts/token.sh alice)
# upload a picture with media first (see "Media") and wait until it is READY; ASSET is its id
curl -si -X POST localhost:8103/api/v1/wallpapers -H "authorization: Bearer $TOKEN" -H 'content-type: application/json' \
  -d "{\"assetId\":\"$ASSET\",\"title\":\"My first\",\"category\":\"NATURE\",\"tags\":[\"forest\",\"fog\",\"forest\"]}" | head -20
# 201, Location, ETag "1"; status PUBLISHED, tags forest and fog once. The same asset again: 409 wallpaper.asset-already-used
# the asset of another user: 403 media.asset-not-owned; an unknown id: 404 media.asset-not-found; an avatar: 409 media.asset-purpose-mismatch
```

The same create with an `Idempotency-Key` (WP-S3 C2b; needs Redis, which `make up` starts):

```
K=$(uuidgen)
for i in 1 2; do curl -si -X POST localhost:8103/api/v1/wallpapers -H "authorization: Bearer $TOKEN" -H "Idempotency-Key: $K" \
  -H 'content-type: application/json' -d "{\"assetId\":\"$ASSET\",\"title\":\"My first\",\"category\":\"NATURE\"}" | grep -E "^HTTP|^location|\"id\""; done
# both 201, the same Location and id; GET /wallpapers shows one wallpaper. The same K with another title: 409 idempotency.key-reused
# a key with a space: 400; docker exec wallpaperhub-redis-1 redis-cli hgetall "idem:catalog:<your user id>:$K" shows the stored answer
```

Edit and delete a wallpaper (WP-S3 C4a; the id of one of your own wallpapers, `$TOKEN` of its author):

```
curl -si localhost:8103/api/v1/wallpapers/$ID -H "authorization: Bearer $TOKEN" | grep -i etag      # ETag: "1"
curl -s -X PATCH localhost:8103/api/v1/wallpapers/$ID -H "authorization: Bearer $TOKEN" -H 'content-type: application/json' \
  -H 'If-Match: "1"' -d '{"title":"A new title"}' | jq '{title, description}'                      # 200, ETag "2"; description is as before
curl -s -o /dev/null -w '%{http_code}\n' -X PATCH localhost:8103/api/v1/wallpapers/$ID -H "authorization: Bearer $TOKEN" \
  -H 'content-type: application/json' -H 'If-Match: "1"' -d '{"title":"x"}'                          # 409 request.version-conflict (the version is 2 now)
curl -s -X PATCH localhost:8103/api/v1/wallpapers/$ID -H "authorization: Bearer $TOKEN" -H 'content-type: application/json' \
  -d '{"description":null}' | jq '.description'                                                       # null: the description is cleared
curl -s -X PUT localhost:8103/api/v1/wallpapers/$ID -H "authorization: Bearer $TOKEN" -H 'content-type: application/json' \
  -d '{"title":"Whole","category":"SPACE"}' | jq '{title, category, tags, description}'               # tags [] and no description: PUT resets what is left out
# another user: 403 wallpaper.not-owner (published wallpaper) or 404 (not published); a moderator may do both
curl -s -o /dev/null -w '%{http_code}\n' -X DELETE localhost:8103/api/v1/wallpapers/$ID -H "authorization: Bearer $TOKEN"   # 204; GET is 404 now
# the same picture can be used for a new wallpaper (POST /wallpapers with the same assetId is 201, not 409 wallpaper.asset-already-used)
```

Favorites (WP-S3 C4b; MongoDB only; `$ID` is a published wallpaper, `$TOKEN` any user):

```
curl -s -X POST localhost:8103/api/v1/wallpapers/$ID/favorite -H "authorization: Bearer $TOKEN" | jq   # {wallpaperId, favorited: true, favoriteCount: n+1}
curl -s -X POST localhost:8103/api/v1/wallpapers/$ID/favorite -H "authorization: Bearer $TOKEN" | jq   # the same count: a second POST changes nothing
curl -s 'localhost:8103/api/v1/users/me/favorites?size=2' -H "authorization: Bearer $TOKEN" | jq '{size, nextCursor, items: [.items[] | {id, favoritedByMe}]}'
# most recently favorited first, no total; with more favorites than size, nextCursor is a string: pass it back
CUR=$(curl -s 'localhost:8103/api/v1/users/me/favorites?size=2' -H "authorization: Bearer $TOKEN" | jq -r .nextCursor)
curl -s "localhost:8103/api/v1/users/me/favorites?size=2&cursor=$CUR" -H "authorization: Bearer $TOKEN" | jq '[.items[].id], .nextCursor'   # null on the last page
curl -s -o /dev/null -w '%{http_code}\n' 'localhost:8103/api/v1/users/me/favorites?cursor=garbage' -H "authorization: Bearer $TOKEN"   # 400 pagination.invalid-cursor
curl -s -o /dev/null -w '%{http_code}\n' 'localhost:8103/api/v1/users/me/favorites?size=101' -H "authorization: Bearer $TOKEN"        # 400 pagination.size-too-large
# the cursor of another user: 400 pagination.invalid-cursor (get it with the token of bob and use it with alice's)
curl -s -X DELETE localhost:8103/api/v1/wallpapers/$ID/favorite -H "authorization: Bearer $TOKEN" | jq   # favorited false, the count is down by one; a second DELETE changes nothing
curl -s -o /dev/null -w '%{http_code}\n' -X POST localhost:8103/api/v1/wallpapers/wp_01ARZ3NDEKTSV4RRFFQ69G5FAV/favorite -H "authorization: Bearer $TOKEN"   # 404
# the count in MongoDB: docker exec wallpaperhub-mongo-1 mongosh --quiet -u root -p root --authenticationDatabase admin catalog --eval "db.wallpapers.find({_id:'$ID'},{favoriteCount:1}).toArray()"
# favoriting twice at once gives one row: for i in 1 2 3 4 5; do curl -s -X POST .../favorite -H ... & done; wait  (then favoriteCount is +1, not +5)
# delete the user on account (DELETE /users/<id>): his favorites are gone and the counts of those wallpapers are down by one each
```

Moderation (WP-S3 C4c; the token of `mod` is a MODERATOR, `$ID` a published wallpaper of alice):

```
MOD=$(.template/scripts/token.sh mod); ALICE=$(.template/scripts/token.sh alice)
curl -s -o /dev/null -w '%{http_code}\n' -X POST localhost:8103/api/v1/wallpapers/$ID/moderation -H "authorization: Bearer $ALICE" -H 'content-type: application/json' -d '{"decision":"REMOVED"}'   # 403, also for an id that does not exist
curl -si -X POST localhost:8103/api/v1/wallpapers/$ID/moderation -H "authorization: Bearer $MOD" -H 'content-type: application/json' -d '{"decision":"REMOVED","reason":"a visible watermark"}' | grep -i '^etag\|"status"'   # 200, REMOVED, the ETag is one higher
curl -s -o /dev/null -w '%{http_code}\n' localhost:8103/api/v1/wallpapers/$ID -H "authorization: Bearer $(.template/scripts/token.sh bob)"   # 404: gone for others; alice and mod still see it
# the same decision again: 200, the same ETag, and no second event (the notification of alice stays at one)
curl -s -X DELETE -o /dev/null -w '%{http_code}\n' localhost:8103/api/v1/wallpapers/$ID -H "authorization: Bearer $ALICE"   # 409 wallpaper.removed-by-moderation
curl -s -X POST localhost:8103/api/v1/wallpapers/$ID/moderation -H "authorization: Bearer $MOD" -H 'content-type: application/json' -d '{"decision":"APPROVED"}' | jq .status   # "PUBLISHED" again
curl -s -o /dev/null -w '%{http_code}\n' -X POST localhost:8103/api/v1/wallpapers/$ID/moderation -H "authorization: Bearer $MOD" -H 'content-type: application/json' -d '{"decision":"MAYBE"}'   # 400
# a wallpaper that waits for media cannot be approved: 409 (REJECTED and REMOVED work)
# the event: Kafka UI (make up-tools), topic catalog.wallpaper.moderated.v1, one message per change; with the stack of notification (WP-S4) alice gets WALLPAPER_MODERATED
```

Search (WP-S3 C5a; the seed has filled the index `wallpapers`, `make run SVC=catalog` after `make up-obs` and `make seed`):

```
curl -s 'localhost:8103/api/v1/wallpapers/search?q=forest' -H "authorization: Bearer $TOKEN" | jq '{totalItems, titles: [.items[].title]}'
curl -s 'localhost:8103/api/v1/wallpapers/search?q=forest&facets=CATEGORY,TAG' -H "authorization: Bearer $TOKEN" | jq '.facets'   # two facets in request order, buckets with the most frequent first
curl -s 'localhost:8103/api/v1/wallpapers/search?q=forst&category=NATURE&tag=fog' -H "authorization: Bearer $TOKEN" | jq '.totalItems'   # a typo still matches (fuzziness), the filters narrow it
curl -s 'localhost:8103/api/v1/wallpapers/search?q=mis&autocomplete=true&size=5' -H "authorization: Bearer $TOKEN" | jq '[.items[].title], .facets'   # title prefix, no facets
curl -s -o /dev/null -w '%{http_code}\n' "localhost:8103/api/v1/wallpapers/search?q=$(printf 'a%.0s' {1..101})" -H "authorization: Bearer $TOKEN"   # 400 search.query-too-long
curl -s -o /dev/null -w '%{http_code}\n' 'localhost:8103/api/v1/wallpapers/search?q=x&size=101' -H "authorization: Bearer $TOKEN"   # 400 pagination.size-too-large
# the fallback: docker stop wallpaperhub-elasticsearch-1, search again: still 200, from MongoDB (text index; the facets you asked for are empty lists,
# a typo no longer matches), the log of catalog says "Elasticsearch cannot answer a search"; after about 5 failed calls the breaker is open for 10 s and no call is sent
# docker start wallpaperhub-elasticsearch-1 and the next search after the breaker closes is from the index again
```

The index follows the wallpapers (WP-S3 C5b; the same stack as for the search, with `make run SVC=catalog`):

```
# create and publish a wallpaper as before (the title "zebra" below), then, about a second later:
curl -s 'localhost:8103/api/v1/wallpapers/search?q=zebra' -H "authorization: Bearer $TOKEN" | jq '{totalItems, titles: [.items[].title]}'   # found, no restart or seed needed
curl -s 'localhost:9200/wallpapers/_doc/<wallpaper id>?_source_includes=title,status,favoriteCount' | jq    # the document of the index
# edit it (PATCH with If-Match) and search for the new title: found; the old title: not found
# a moderator removes it (POST .../moderation {"decision":"REMOVED"}): gone from the search and from the index (found: false); APPROVED brings it back
# the author deletes it (DELETE): found: false
# stop elasticsearch, publish a wallpaper (201 as always, the log of catalog says "are not in the index yet, will be tried again" every 10 s),
# start elasticsearch: within about 10 s the wallpaper is in the index
# delete the user of a wallpaper at account: every wallpaper of that author is out of the index (the log says how many documents)
```

The reconcile (WP-S3 C5c; to see it soon, run catalog in host mode (`make host SVC=catalog`) with `CATALOG_SEARCH_RECONCILE_INITIAL_DELAY=5s` and `CATALOG_SEARCH_RECONCILE_INTERVAL=30s` in its environment, or wait one minute after the start of the container):

```
# the log of catalog has, once per run: "the search index was compared with MongoDB: N wallpapers looked at, 0 to write, 0 to remove"
# a favorite: favorite a wallpaper as bob, then the index still has the old favoriteCount (curl localhost:9200/wallpapers/_doc/<id>?_source_includes=favoriteCount);
# after the next run the log says "1 to write" and the index has the new count
# a document that is not there: curl -XDELETE localhost:9200/wallpapers/_doc/<id> (a published wallpaper), the next run says "1 to write" and the document is back
# a document that should not be there: curl -XPUT localhost:9200/wallpapers/_doc/wp_00000000000000000000000000 -H 'content-type: application/json' -d '{"title":"ghost","tags":[],"category":"NATURE","status":"PUBLISHED","authorId":"x","favoriteCount":0,"createdAt":"2026-12-01T00:00:00Z","updatedAt":"2026-12-01T00:00:00Z"}'
#   the search does not show it (MongoDB does not know it), the next run says "1 to remove" and the document is gone
# stop elasticsearch: the run logs "the search index could not be compared with MongoDB" and the next one after it is back works
```

A wallpaper that waits for media (WP-S3 C2c; needs Kafka and Schema Registry, `make up` starts them, and media running with its pipeline):

```
# upload a picture (see "Media") and create the wallpaper at once, before the pipeline is done (a second or two for a small picture)
curl -s -X POST localhost:8103/api/v1/wallpapers -H "authorization: Bearer $TOKEN" -H 'content-type: application/json' \
  -d "{\"assetId\":\"$ASSET\",\"title\":\"Waiting\",\"category\":\"NATURE\"}" | jq '{id, status, variants: (.variants|length)}'
# PENDING_MEDIA with no variants (if it is PUBLISHED already the pipeline was faster: upload a new picture and be quicker)
sleep 3; curl -s localhost:8103/api/v1/wallpapers/$ID -H "authorization: Bearer $TOKEN" | jq '{status, variants: (.variants|length), dimensions}'
# PUBLISHED with variants and dimensions; ETag is now "2"; the wallpaper is in GET /wallpapers
# a picture that media refuses (see 30-media-rejection, for example a file that is too small): the wallpaper becomes REJECTED
# the dead-letter topic of a bad event: media.asset.processed.v1.dlq (Kafka UI or kafka-console-consumer)
```

The author of a wallpaper follows account (WP-S3 C3; needs Kafka, Schema Registry, account and catalog running):

```
# change the display name: PATCH /users/me {"displayName":"New Name"} on account (:8101)
# a moment later every wallpaper of that user shows it: GET /wallpapers?... -> items[].author.displayName (the ETag of the wallpapers is the same as before)
# the same for a new avatar: PUT /users/me/avatar, and once media has processed it the wallpapers show the new avatarUrl
# delete the user: DELETE /users/<id> on account (204); the wallpapers of that user are gone from GET /wallpapers and GET /wallpapers/<id> is 404
# in MongoDB: docker exec wallpaperhub-mongo-1 mongosh --quiet -u root -p root --authenticationDatabase admin catalog --eval "db.wallpapers.find({'author.id':'<id>'},{status:1,version:1}).toArray()" shows REMOVED and version + 1
# the token of a deleted user no longer works: read the wallpapers with another user's token (404, and gone from the list)
# a bad event ends in account.user.profile-updated.v1.dlq or account.user.deleted.v1.dlq at once; an event that fails at every hop (MongoDB away for more than about 35 s) ends there too, and the old author stays until the next change of the profile
# a replay: stop catalog, delete the dedupe keys (docker exec wallpaperhub-redis-1 sh -c "redis-cli --scan --pattern 'dedup:catalog:*' | xargs -r redis-cli del"), reset the offsets of the group `catalog` on the topic (kafka-consumer-groups --reset-offsets --to-earliest --execute), start catalog: the log says `0 wallpapers changed`
```

The event of a published wallpaper (WP-S3 C2d; Kafka UI: `make up-tools T=kafka-ui`):

```
# create a wallpaper from a READY asset (or wait for a PENDING_MEDIA one to become PUBLISHED): one record on catalog.wallpaper.published.v1
# key = the wallpaper id, headers event-id (the same UUID on every build), correlation-id and traceparent; the value has wallpaperId, authorId, title,
# category, tags, thumbnailUrl and occurredAt; a wallpaper that is PENDING_MEDIA or REJECTED gives no record
# read it (the key is a string: without key.deserializer the Avro console consumer stops with "Unknown magic byte!"):
# docker exec wallpaperhub-schema-registry-1 kafka-avro-console-consumer --bootstrap-server kafka:29092 --topic catalog.wallpaper.published.v1 --from-beginning --property schema.registry.url=http://localhost:8081 --property print.key=true --property key.deserializer=org.apache.kafka.common.serialization.StringDeserializer 2>/dev/null
# the headers: the same with docker exec wallpaperhub-kafka-1 kafka-console-consumer --bootstrap-server kafka:29092 --topic ... --from-beginning --timeout-ms 5000 --property print.key=true --property print.headers=true
# with Kafka stopped (docker stop wallpaperhub-kafka-1) a create is still 201 and the log of catalog says "could not be published and is lost";
# the event is not sent later, the wallpaper stays PUBLISHED
```

With account stopped (`docker stop wallpaperhub-account-1`) create is `503 upstream.unavailable` and nothing is saved; reads still work. With media stopped the answer is the same `503`; on Docker Desktop the first one takes about 4 s (the name `media` is no longer resolved), the next ones are fast.

GraphQL (WP-S3 C6; needs `make run SVC=catalog` and, for the authors, `make run SVC=account`; `make seed` for the wallpapers; the queries are the examples of the contract, `contracts/graphql/examples`):

```
TOKEN=$(.template/scripts/token.sh alice)
gql() { jq -n --rawfile q "$1" --argjson v "${2:-null}" --arg op "${3:-}" '{query: $q, variables: $v, operationName: (if $op == "" then null else $op end)}' \
  | curl -s localhost:8103/graphql -H "authorization: Bearer $TOKEN" -H 'content-type: application/json' \
      -H 'accept: application/graphql-response+json, application/json' ${LANG_HDR:+-H "accept-language: $LANG_HDR"} -d @-; }
gql contracts/graphql/examples/wallpapers-page.graphql | jq '.data.wallpapers | {totalCount, pageInfo, titles: [.edges[].node.title]}'
# 20 wallpapers, pageInfo.hasNextPage true, endCursor is the cursor of the last edge. The authors (displayName, avatarUrl) come from account
AFTER=$(gql contracts/graphql/examples/wallpapers-page.graphql | jq -r '.data.wallpapers.pageInfo.endCursor')
ID=$(gql contracts/graphql/examples/wallpapers-page.graphql | jq -r '.data.wallpapers.edges[0].node.id')
gql contracts/graphql/examples/wallpapers-page.graphql '{"after":"'$AFTER'"}' | jq '.data.wallpapers | {first: .edges[0].node.id, hasNextPage: .pageInfo.hasNextPage}'   # the next 20
gql contracts/graphql/examples/wallpapers-page.graphql '{"after":"abc"}' | jq '.errors[0] | {message, extensions}'   # BAD_USER_INPUT, reason pagination.invalid-cursor
gql contracts/graphql/examples/me.graphql | jq '.data.me | {id, roles, favorites: .favorites.totalCount, own: [.wallpapers.edges[].node.status]}'
gql contracts/graphql/examples/favorite.graphql '{"id":"'$ID'"}' Favorite | jq .data       # favoriteCount + 1, favoritedByMe true; twice changes nothing
gql contracts/graphql/examples/favorite.graphql '{"id":"'$ID'"}' Unfavorite | jq .data
gql contracts/graphql/examples/search.graphql '{"q":"forest","facets":["CATEGORY","TAG"]}' | jq '.data.search | {total: .wallpapers.totalCount, facets}'
```

What to look for:

```
# one account call for the page (account does not log its gRPC calls, so read the trace of the request in Tempo, `make up-obs`): two spans, the client's and
# account's, of ONE GetUsersByIds for a page of any size, and none of GetUser
TID=$(docker logs wallpaperhub-catalog-1 2>&1 | grep '"POST /graphql' | tail -1 | jq -r .trace_id); sleep 20
curl -s -H 'accept: application/json' localhost:3200/api/traces/$TID | jq '[.. | objects | select(has("spanId")) | .name | select(test("GetUsersByIds"))] | length'   # 2
# account stopped (docker stop wallpaperhub-account-1): the same page still answers, the authors are the names stored with the wallpapers
# errors: first 0 or 101, a wrong cursor, an unknown field, a wallpaper of another user's PENDING_MEDIA with favoriteWallpaper all give errors[0].extensions.code
# (BAD_USER_INPUT, BAD_USER_INPUT, BAD_USER_INPUT, NOT_FOUND) and extensions.reason (for example pagination.size-too-large); with LANG_HDR=de the message is German
# a hidden or unknown id: {"data":{"wallpaper":null}}; no token: HTTP 401 problem+json (the security chain answers before GraphQL)
# the schema does not come from a copy, and the IMAGE has it (catalog/Dockerfile copies contracts/graphql; the jar on the host is not what runs):
docker cp wallpaperhub-catalog-1:/app/app.jar /tmp/app.jar && unzip -p /tmp/app.jar BOOT-INF/classes/graphql/catalog.graphqls | diff - contracts/graphql/catalog.graphqls && echo "the image has the contract"
```

## Catalog collections

Optional (C7d): the caller's own collections of wallpaper ids, `/api/v1/collections`. With catalog running (`make run SVC=catalog`) and `make seed` (alice has two collections, bob one, judy none):

```
c() { local u=$1 m=$2 p=$3; shift 3; curl -s -X "$m" "localhost:8103/api/v1$p" -H "authorization: Bearer $(.template/scripts/token.sh "$u")" -H 'content-type: application/json' "$@"; echo; }
c alice GET /collections | jq '{totalItems,items:[.items[]|{id,title}]}'     # 2, newest first; ?sort=title,asc | createdAt,asc | createdAt,desc (default), page, size (up to 100)
K=$(uuidgen); BODY='{"title":"Forests","description":"Green","wallpaperIds":["wp_01M339EKP0DKWNX60KM3R9NE0K"]}'
c alice POST /collections -i -H "Idempotency-Key: $K" -d "$BODY"            # 201, Location /api/v1/collections/col_..., ETag: "0"; the same command again: the same 201 and no second collection
ID=$(c alice GET '/collections?size=1' | jq -r '.items[0].id')              # the newest one
c alice GET /collections/$ID -i                                             # 200 with the ETag
c alice PUT /collections/$ID -H 'If-Match: "0"' -d '{"title":"Fog"}' | jq '{title,description,wallpaperIds}'   # ETag "1"; description null and wallpaperIds [] (PUT replaces everything)
c alice PUT /collections/$ID -H 'If-Match: "0"' -d '{"title":"x"}' | jq '{status,code}'                       # 409 request.version-conflict
c bob GET /collections/$ID | jq .status                                     # 404, the same as an unknown id (also PUT and DELETE)
c alice DELETE /collections/$ID                                             # 204 without a body, then 404
```

The same `Idempotency-Key` with another body is `409 idempotency.key-reused`. A key is 1 to 64 characters of `A-Za-z0-9_-`: `Idempotency-Key: bad key!` is `400 Pattern`, a one-letter key is valid. A `PUT` without `If-Match` always applies; an `If-Match` that is not a number is `409` too. A wallpaper id is only checked for its form (`wp_` + 26 characters), not for existence; duplicates are dropped, first order kept; at most 200 ids, and a title of 1 to 100 characters. The title sort is binary (`y` comes after `Space`). The `Size` message says "characters long" also for the list of ids: it is the template's `validation.Size`. With Redis stopped a `POST` without a key still works and one with a key is `503` (the key is claimed first, so nothing is created); with MongoDB stopped every call is `503`, as for the wallpapers.

Deleting a user (`account.user.deleted.v1`) deletes his collections. Try it with judy, who owns nothing else (she stays deleted until the stack is recreated):

```
JUDY=00000000-0000-4000-8000-000000000012
c judy POST /collections -d '{"title":"Judy one"}' | jq -r .id
curl -s -o /dev/null -w '%{http_code}\n' -X DELETE localhost:8101/api/v1/users/$JUDY -H "authorization: Bearer $(.template/scripts/token.sh judy)"   # 204
sleep 10
docker exec wallpaperhub-mongo-1 mongosh --quiet -u root -p root --authenticationDatabase admin catalog --eval "db.collections.countDocuments({ownerId:'$JUDY'})"   # 0
docker logs wallpaperhub-catalog-1 --since 2m 2>&1 | grep "collections deleted"   # "... 0 wallpapers changed, 1 collections deleted"
```

## Catalog counters and trending

Nothing in the API shows them (the contract has no field and no endpoint for them): look in Redis and MongoDB. With catalog running (`make run SVC=catalog`) and the stack up (`make up`, `make seed`):

```
ID=wp_01M339EKP0DKWNX60KM3R9NE0K   # Misty Pines, a PUBLISHED wallpaper of alice (the seed gives it viewCount 3090); bob is not the author
R="docker exec wallpaperhub-redis-1 redis-cli"
M="docker exec wallpaperhub-mongo-1 mongosh --quiet -u root -p root --authenticationDatabase admin catalog --eval"
curl -s localhost:8103/api/v1/wallpapers/$ID -H "authorization: Bearer $(.template/scripts/token.sh bob)" > /dev/null
$R get cnt:view:$ID        # 1, until the next flush (within a minute); empty after it
$R pfcount hll:views:$ID   # the unique viewers: 1 (bob again changes nothing, carol makes 2)
$M "db.wallpapers.find({_id:'$ID'},{viewCount:1,version:1,updatedAt:1}).toArray()"   # after the flush: viewCount 3091 (Long), version and updatedAt as before
$R zrevrange zset:trending 0 9 withscores   # at most 5 minutes after the start of catalog and then every 5 minutes
$R zscore zset:trending $ID                 # (unique viewers + 5 * favoriteCount) / (age in hours + 2) ^ 1.5
$R ttl lock:counter-flush                   # the lock of a job: the seconds left of its window (0 to 50, -2 between two runs)
```

Alice reading her own wallpaper, a moderator reading one that is not `PUBLISHED`, a list and a favorite are not views. The flush logs nothing when it works: look at the empty `cnt:view` key and at `viewCount`. A flush that MongoDB refuses logs `the job counter-flush failed` and the counts stay in Redis. `catalog.counters.enabled=false` (`CATALOG_COUNTERS_ENABLED=false`) turns the counting and both jobs off.

The compose file gives the catalog container a fixed list of variables, so `CATALOG_COUNTERS_*` and `CATALOG_TRENDING_INTERVAL` do not reach it. To change them run catalog in host mode (`make host SVC=catalog`, then `set -a; . .template/infra/host/catalog.env; set +a; CATALOG_COUNTERS_FLUSH_INTERVAL=10s CATALOG_TRENDING_INTERVAL=30s java -jar catalog/target/catalog.jar`, and `make unhost SVC=catalog` at the end). The development Redis keeps nothing on disk: after `docker stop wallpaperhub-redis-1` the counters, the viewer sets (`hll:views:*`) and `zset:trending` are gone, which is why the unique viewers start again.

## Catalog metrics

With `make up-obs` and catalog running (`make run SVC=catalog`, with account, media, Elasticsearch and Kafka up), open Grafana, Explore, Prometheus (<http://localhost:3000>), Code mode:

```
circuit_breaker_state{job="catalog-service"}                    # name="elasticsearch", "elasticsearch-index", "account", "media", "keycloak": 0 closed, 1 half open, 2 open
kafka_consumer_lag{group="catalog"}                             # media.asset.processed.v1 and .rejected.v1, account.user.profile-updated.v1 and .deleted.v1, and their .retry topics
```

To see them move: `docker compose stop elasticsearch`, then search five times (`curl -s 'localhost:8103/api/v1/wallpapers/search?q=forest' -H "authorization: Bearer $TOKEN"`, five failures in a row open it): `name="elasticsearch"` is `2` and the searches answer from the fallback, it goes to `1` after the open time and to `0` when Elasticsearch is back; stop account and create or list wallpapers for the same effect on `name="account"` (the author comes from the snapshot meanwhile). Metrics reach Prometheus every 10 s or so. The lag is `0` while the consumer is idle. (The job name may differ: look at `{__name__="circuit_breaker_state"}` once.)

A breaker that is half open (1) closes only when a call succeeds, so keep calling after the dependency is back, with a token fetched for each call (the tokens last a few minutes). After a restart of catalog (`make conformance ... --lifecycle` does one) `instance` changes and the old series stay for about 5 minutes. `keycloak` does not move in a short test: the token of the service is cached.

To see the lag move, stop MongoDB (`docker stop wallpaperhub-mongo-1`), upload a picture (the `media.asset.processed.v1` event cannot be handled), start MongoDB about 12 s later: `kafka_consumer_lag{group="catalog",topic="media.asset.processed.v1.retry.2"}` is `1` from about 8 s to about 38 s after the upload, the main topic stays `0`. Do not keep MongoDB away for more than about 35 s: the event would go to the `.dlq`.

## Catalog: chaos and the system flows

```
make up-obs && make seed                   # the infrastructure, the users and the seeded wallpapers (schemas included)
make up-chaos                              # account, media, catalog and notification (real), the gateway behind Toxiproxy
make chaos-run S=account-down              # wallpaper and search still 200 (catalog reads do not call account)
make chaos-run S=account-slow
make chaos-run S=elasticsearch-down        # search 200 from the MongoDB fallback within 4 s; browse 200
make chaos-run S=mongo-down                # 503 during the fault, 200 again within 60 s
make chaos-run S=redis-down
```

The scenarios send only a few requests, so `circuit_breaker_state{name="elasticsearch"}` (see "Catalog metrics") stays 0 during `elasticsearch-down`. To see a breaker act, take the proxy down yourself, for example `curl -s -X POST localhost:8474/proxies/catalog-elasticsearch -d '{"enabled":false}'` and search five times in a row (or `catalog-account` and ask for `author` over GraphQL), then `{"enabled":true}` again. Through the gateway a `GET` that answers `5xx` is tried three times (the retry policy of Envoy), so `mongo-down` takes three times what catalog alone takes. The flows of README 4.1 (`make e2e-system`) need account, media and catalog running (`make run SVC=account`, `media`, `catalog`; or `make up-chaos` then `make e2e-system`). `20-wallpaper-lifecycle` ends with the notification of the moderation, which needs notification (WP-S4): against the mock that last request fails, everything before it is catalog's.

## Notification

Inbox, preferences and the admin test (WP-S4 N1; the entries from events come with N2). With `make up-obs`, `make seed`, `make run SVC=account` and `make run SVC=notification` (account is asked for the language of a profile and for the recipient of a test notification). The seed gives alice 11 entries (2 unread), admin one read `WELCOME` in Spanish, bob and carol stored preferences; `erin` (es) and `grace` (de) can log in and have none (`ivan` has a profile in account but no login):

```
BASE=localhost:8104/api/v1
R="docker exec wallpaperhub-redis-notification-1 redis-cli"
ADMIN=00000000-0000-4000-8000-000000000003; ALICE=00000000-0000-4000-8000-000000000001
n() { local u=$1 m=$2 p=$3; shift 3; curl -s -X "$m" "$BASE$p" -H "authorization: Bearer $(.template/scripts/token.sh "$u")" -H 'content-type: application/json' "$@"; echo; }
n alice GET /notifications | jq '{totalItems,totalPages,types:[.items[].type]}'    # 11, newest first; ?unread=true | false, ?sort=createdAt,asc, ?page=0&size=20 (up to 100)
U=$(n alice GET '/notifications?unread=true' | jq -r '.items[0].id')
n alice POST /notifications/$U/read -i                                             # 204; again: 204 and the same readAt; another user's or an unknown id: 404 notification.not-found
n admin POST /admin/notifications/test -H "Idempotency-Key: $(uuidgen)" -d '{"message":"Hello"}' | jq .   # 201, a TEST entry for admin; the same key and body again: the same entry
n admin POST /admin/notifications/test -d "{\"userId\":\"$ALICE\",\"message\":\"For alice\"}" | jq .          # for alice (account must know her; any other user: 403)
n erin GET /notification-preferences -i                                            # the defaults: ETag "0" and the language of the profile (es)
n erin PUT /notification-preferences -i -H 'If-Match: "0"' -d '{"locale":"de","channels":{"email":false,"inApp":true},"digest":{"enabled":false}}'   # 200, ETag "1"; the same If-Match again: 409 request.version-conflict
```

What is in Redis (the notification instance, AOF on):

```
$R ZREVRANGE inbox:$ADMIN 0 4          # the ids, newest first (an inbox keeps the newest 500)
$R ZRANGE inbox:unread:$ADMIN 0 -1
$R HGETALL notif:$U; $R TTL notif:$U   # the entry; about 90 days (7776000 s)
$R HGETALL prefs:$ADMIN                # after a PUT
docker exec -it wallpaperhub-redis-notification-1 redis-cli SUBSCRIBE inbox:live:$ADMIN   # then a test notification for admin: {"event":"notification","id":...,"data":{...}} arrives
```

The first lookup in account after a cold start can miss the 300 ms deadline: a test notification for another user is then `503 upstream.unavailable` once (repeat it), and the preferences of a user without stored ones answer `en` for that call. With account stopped the preferences still answer `200` with `en` in about 1 s (3 attempts of 300 ms) and a test for another user is `503`, one for yourself still works. With Redis stopped every call here is `503` in about 0.5 s, and the data is there again after the start. An inbox keeps the newest 500: `for i in $(seq 520); do n admin POST /admin/notifications/test -d '{"message":"bulk"}' > /dev/null; done`, then `$R ZCARD inbox:$ADMIN` is 500.

### Notification: the entries from events (WP-S4 N2)

With the stack of the section above and media and catalog as well (`make run` for `SVC=account`, `media`, `catalog` and `notification`; notification needs Kafka and Schema Registry now). One step per event: registration, publication, moderation, rejection, deletion. The helpers are the `n` of the section above, here through a general `api`:

```
tok() { if [ "$1" = nina ]; then PASSWORD=Correct-horse-1 .template/scripts/token.sh nina; else .template/scripts/token.sh "$1"; fi; }
api() { local port=$1 u=$2 m=$3 p=$4; shift 4; curl -s -X "$m" "localhost:$port/api/v1$p" -H "authorization: Bearer $(tok "$u")" "$@"; echo; }
n() { local u=$1 m=$2 p=$3; shift 3; api 8104 "$u" "$m" "$p" -H 'content-type: application/json' "$@"; }
inbox() { n "$1" GET '/notifications?size=10' | jq -r '.items[] | "\(.createdAt[0:19])  \(.type)  read=\(.read)  \(.title) | \(.body)"'; }
REG=$(curl -s -X POST localhost:8101/api/v1/registrations -H 'content-type: application/json' -d '{"username":"nina","email":"nina@example.test","password":"Correct-horse-1","displayName":"Nina","locale":"de"}'); NINA=$(echo "$REG" | jq -r .id)
sleep 5; inbox nina                                    # WELCOME in German ("Willkommen bei Wallpaper Hub")
EV=$(docker logs wallpaperhub-notification-1 --since 2m 2>&1 | grep "for user $NINA" | grep -o 'event [0-9a-f-]*' | head -1 | cut -d' ' -f2)
$R TTL dedup:notification:$EV                          # about 604800 (7 days)
python3 .template/e2e/fixtures/make_fixtures.py unique /tmp/nina1.png
AID=$(api 8102 nina POST /media -F purpose=WALLPAPER -F 'file=@/tmp/nina1.png;type=image/png' | jq -r .assetId)   # wait for READY: api 8102 nina GET /media/$AID | jq -r .status
WID=$(api 8103 nina POST /wallpapers -H 'content-type: application/json' -H "Idempotency-Key: $(uuidgen)" -d "{\"assetId\":\"$AID\",\"title\":\"Nina Sunrise\",\"tags\":[\"nina\"],\"category\":\"NATURE\"}" | jq -r .id)
sleep 8; inbox nina                                    # + WALLPAPER_PUBLISHED (data.wallpaperId)
api 8103 mod POST /wallpapers/$WID/moderation -H 'content-type: application/json' -d '{"decision":"REMOVED","reason":"copyright complaint"}' | jq -r .status
sleep 6; inbox nina                                    # + WALLPAPER_MODERATED (data: decision REMOVED, wallpaperId)
cp .template/e2e/fixtures/tiny-100x100.png /tmp/tiny1.png
api 8102 nina POST /media -F purpose=WALLPAPER -F 'file=@/tmp/tiny1.png;type=image/png' | jq -r .assetId
sleep 6; inbox nina                                    # + ASSET_REJECTED with the text of the reason TOO_SMALL (a second rejection needs another file: echo 2 >> /tmp/tiny2.png)
n nina PUT /notification-preferences -H 'If-Match: "0"' -d '{"locale":"es","channels":{"email":true,"inApp":true},"digest":{"enabled":true}}' -o /dev/null -w '%{http_code}\n'   # what the user stored wins: the next entry is Spanish
n nina PUT /notification-preferences -H 'If-Match: "1"' -d '{"locale":"es","channels":{"email":true,"inApp":false},"digest":{"enabled":true}}' -o /dev/null -w '%{http_code}\n'  # inApp off: no entry; the log says "switched the in-app channel off, no entry"
api 8101 nina DELETE /users/$NINA -o /dev/null -w '%{http_code}\n'    # 204; about 8 s later $R EXISTS inbox:$NINA inbox:unread:$NINA prefs:$NINA is 0
docker logs wallpaperhub-notification-1 --since 2m 2>&1 | grep "deleted, " | cut -c1-230   # "event ...: user ... deleted, 5 entries removed, preferences: true"
```

The deletion is `DELETE /api/v1/users/{id}` of account with the user's own token (`/users/me` is `400`). Retry: stop the notification Redis (`docker stop wallpaperhub-redis-notification-1`), register a user, start Redis again 10 s later: the log says `an event of account.user.registered.v1 goes to account.user.registered.v1.retry.1: Redis did not answer for the dedupe of an event`, then `... retry.1 goes to ... retry.2` 5 s later (the Redis was still starting), and 30 s after that `event ...: entry ... (WELCOME) for user ...`; nothing reaches `.dlq`. The moderation flow of `make e2e-system` (`20-wallpaper-lifecycle`) ends with the entry that was missing against the mock, `WALLPAPER_MODERATED` for the author; it passed with the real notification on 25 Dec 2026.

### Notification: the push stream (WP-S4 N3a)

Server-Sent Events, with the same stack as above (`BASE`, `R` and `ADMIN` from the block of this section "Notification", and two helpers: a token lives 5 minutes, so every call asks for a new one). Two terminals: one holds the stream open, the other makes entries and checks Redis. `-N` switches off the buffering of `curl`. Paste this in both:

```
auth() { echo "authorization: Bearer $(.template/scripts/token.sh admin)"; }
send() { curl -s -X POST $BASE/admin/notifications/test -H "$(auth)" -H 'content-type: application/json' -H "Idempotency-Key: $(uuidgen)" -d "{\"message\":\"$1\"}" | jq -r .id; }
```

Tickets and refusals:

```
curl -i $BASE/notifications/stream                           # 401 unauthorized, WWW-Authenticate: Bearer
curl -i -X POST $BASE/notifications/stream-tickets           # 401 (a ticket is asked for with the token)
TICKET=$(curl -s -X POST $BASE/notifications/stream-tickets -H "$(auth)" | jq -r .ticket)   # 201 {ticket, expiresInSeconds: 30}
curl -i -N --max-time 20 "$BASE/notifications/stream?ticket=$TICKET"   # 200 text/event-stream, Cache-Control: no-cache, X-Accel-Buffering: no; `:connected` at once, a heartbeat after 15 s
curl -i "$BASE/notifications/stream?ticket=$TICKET"          # 401 stream.ticket-invalid (used)
OLD=$(curl -s -X POST $BASE/notifications/stream-tickets -H "$(auth)" | jq -r .ticket)
sleep 31; curl -i "$BASE/notifications/stream?ticket=$OLD"   # 401 stream.ticket-invalid (expired)
```

Live push, for the right user only (terminal 1 holds the stream, terminal 2 makes entries):

```
curl -N -H "$(auth)" $BASE/notifications/stream              # terminal 1: a heartbeat (no id, {"time": ...}) every 15 s
LAST=$(send seen); echo $LAST                                # terminal 2: terminal 1 shows   id: ntf_...  event: notification  data: {...}
curl -s -X POST $BASE/admin/notifications/test -H "$(auth)" -H 'content-type: application/json' -d "{\"userId\":\"$ALICE\",\"message\":\"for alice\"}" | jq .id   # 201, and nothing shows in terminal 1 (a 503 once is account's cold start: repeat)
```

The `createdAt` of an entry is the same on the live frame and in a replay (milliseconds). Replay: close terminal 1 (Ctrl-C), make two more entries, ask for what came after `$LAST`:

```
send missed-1; send missed-2
curl -N --max-time 5 -H "$(auth)" -H "Last-Event-ID: $LAST" $BASE/notifications/stream   # missed-1, then missed-2, oldest first
curl -N --max-time 5 -H "$(auth)" -H "Last-Event-ID: nope"  $BASE/notifications/stream   # an id the inbox does not know: the newest 100 entries (here all of them), oldest first
```

The limit and the leases (the notification Redis). Empty `conn:` first, because a stream that a client has left keeps its place for a while (see "a client that has gone"):

```
$R DEL conn:$ADMIN
for i in 1 2 3; do curl -sN -H "$(auth)" $BASE/notifications/stream > /tmp/sse$i.log & done; sleep 2
curl -i --max-time 5 -H "$(auth)" $BASE/notifications/stream    # 429 stream.too-many-connections
send fan-out; sleep 1; grep -c fan-out /tmp/sse[123].log        # 1 in each file
$R ZRANGE conn:$ADMIN 0 -1 WITHSCORES; sleep 16
$R ZRANGE conn:$ADMIN 0 -1 WITHSCORES                           # one member per open stream, the score is the end of its lease in ms: each is about 15000 higher
```

A client that has gone (the three streams from above are still open): the place must be given back and not taken again. The server notices only when a write fails, which can take up to a minute on Docker Desktop, so watch `MONITOR` (90 s) instead of counting after a fixed wait:

```
kill $(jobs -p)
timeout 90 docker exec wallpaperhub-redis-notification-1 redis-cli MONITOR | grep --line-buffered "conn:$ADMIN"
# every 15 s a ZADD and a PEXPIRE per stream while the writes still succeed, then a ZREM per stream and NOTHING after it
$R ZCARD conn:$ADMIN                                           # 0 (a ZADD after a ZREM for the same id was the bug of the first version)
docker logs wallpaperhub-notification-1 2>&1 | grep -cE '"level":"error"|Failure in @ExceptionHandler'   # 0: a client that goes away is no error
```

Redis down: open a stream, `docker stop wallpaperhub-redis-notification-1`: at the next heartbeat (at most 15 s) the client gets `event: error` with a `503 upstream.unavailable` problem and the stream ends; after `docker start` a new stream works at once and a reconnect with `Last-Event-ID` replays what was missed. A stream that is open while Redis is down only between two heartbeats (stop, `sleep 5`, start) stays open, and an entry made 10 s later arrives on it (the listener container resubscribes by itself).

Shutdown with a stream open: the streams are ended when the context closes, so the container stops at once and gives the places back:

```
curl -N -H "$(auth)" $BASE/notifications/stream                # terminal 1: ends by itself, back at the prompt
$R ZCARD conn:$ADMIN                                           # terminal 2: 1
time docker stop wallpaperhub-notification-1                   # about 1-2 s (not the 10 s of Docker's stop timeout)
docker inspect -f '{{.State.ExitCode}}' wallpaperhub-notification-1   # 143 (137 means it was killed)
$R ZCARD conn:$ADMIN                                           # 0
docker start wallpaperhub-notification-1
```

### WebSocket (N3b)

Same ticket, same limit of three (SSE and WebSocket count together), same frames as JSON text. `websocat` is the simplest client (`cargo install websocat`, or the release binary); with Node, `npx wscat` does the same.

```
TICKET=$(curl -s -X POST -H "$(auth)" $BASE/notifications/stream-tickets | jq -r .ticket)
websocat "ws://$BASE/notifications/ws?ticket=$TICKET"         # terminal 1: a heartbeat frame every 15 s
websocat -H "$(auth)" "ws://$BASE/notifications/ws"           # the same with the access token instead of a ticket
curl -s -X POST -H "$(auth)" -H 'content-type: application/json' -H "Idempotency-Key: $(uuidgen)" $BASE/admin/notifications/test -d '{"message":"Hello"}'   # terminal 2: a frame {"event":"notification","id":...,"data":{...}} in terminal 1
$R ZCARD conn:$ADMIN                                           # one place per open socket
```

Refusals come as an HTTP answer before the upgrade (so `curl` shows them, not `websocat`'s close code):

```
curl -si -H 'Connection: Upgrade' -H 'Upgrade: websocket' -H 'Sec-WebSocket-Version: 13' -H 'Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==' "$BASE/notifications/ws"                   # 401 + WWW-Authenticate
curl -si -H 'Connection: Upgrade' -H 'Upgrade: websocket' -H 'Sec-WebSocket-Version: 13' -H 'Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==' "$BASE/notifications/ws?ticket=nope"      # 401 stream.ticket-invalid
```

A fourth connection (any mix of SSE and WebSocket) is `429 stream.too-many-connections`. Redis down: at the next heartbeat the client gets an `error` frame (`503 upstream.unavailable`) and the close code 1011; `docker stop wallpaperhub-notification-1` closes the sockets with 1001 at once and `ZCARD conn:$ADMIN` goes to 0. Wait a minute after a Redis outage before that check: places that could not be given back stay until their lease ends. There is no replay: after a reconnect call `GET /notifications`.

Not tried by hand yet: a browser `EventSource` (it cannot send a token, hence the ticket), a browser `WebSocket`, and the stream or the socket through the gateway.

### E-mail (N4a)

Mailpit catches every mail: web UI <http://localhost:8025>, API on the same port. Needs `make up-obs` (it includes Mailpit), `make run` for account and notification.

```
MP=localhost:8025/api/v1
curl -s -X DELETE $MP/messages                                  # start clean
# 1. a welcome mail: register a user (the body of the account section above), then:
curl -s $MP/messages | jq '.messages[] | {To: .To[0].Address, Subject, Created}'
curl -s $MP/message/$(curl -s $MP/messages | jq -r '.messages[0].ID') | jq -r '.Text'   # greeting, body, signature, footer, in the language of the registration
# 2. preferences: no mail when the channel is off
n erin PUT /notification-preferences -H 'If-Match: "0"' -d '{"locale":"en","channels":{"email":false,"inApp":true},"digest":{"enabled":true}}'   # (the n helper of the section above) then publish or moderate a wallpaper of erin: an inbox entry, no mail
# 3. the queue in Redis
$R ZCARD queue:email:due                                        # 0 when the worker is keeping up
$R ZCARD queue:email:processing                                 # 0 between two looks
$R LLEN queue:email:dead                                        # 0
```

Moderation with a reason (`POST /wallpapers/{id}/moderation`, `{"decision":"REJECTED","reason":"not a wallpaper"}`): the mail has the line `Reason: not a wallpaper` before the signature, the inbox entry has not.

Mailpit down: `docker stop wallpaperhub-mailpit-1`, make an event (register or publish), `$R ZCARD queue:email:due` shows the job between two tries (during a try it is in `queue:email:processing`), the log of notification has `mail eml_... failed (attempt 1: ...), again in 10 s`, then 20 s, 40 s, 80 s; `docker start wallpaperhub-mailpit-1` before the fifth and the mail arrives once. After the fifth failure the job is in `$R LRANGE queue:email:dead 0 -1` (with the address and text: it is the primary database) and the log has `is given up`.

An address that is no address (set one in account by hand, for example in Postgres) is dead-lettered at once with `the mail cannot be built`.

A recipient that the server refuses (given up at the first attempt): swap Mailpit for one in chaos mode under the same name, and switch back afterwards. Wait 35 s after the swap, the JVM caches the address of `mailpit`.

```bash
NET=$(docker inspect wallpaperhub-mailpit-1 -f '{{range $k,$v := .NetworkSettings.Networks}}{{$k}} {{end}}' | awk '{print $1}')
docker stop wallpaperhub-mailpit-1
docker run -d --rm --name mailpit-chaos --network $NET --network-alias mailpit -p 127.0.0.1:8025:8025 -e MP_ENABLE_CHAOS=true axllent/mailpit:v1.33.1
sleep 35
curl -s -X PUT localhost:8025/api/v1/chaos -H 'content-type: application/json' -d '{"Recipient":{"ErrorCode":550,"Probability":100}}'
# make an event (register a user): the log has "is given up (attempt 1: ...)", $R LLEN queue:email:dead grows by one
docker stop mailpit-chaos; docker start wallpaperhub-mailpit-1
```

Not tried by hand yet: the three languages in a mail client (Mailpit shows the text), a login to a real SMTP server (`SMTP_USERNAME`, `SMTP_PASSWORD`), and several instances taking jobs from the same queue.

#### E-mail failover (N4b)

There is no real provider, so a small container on the Compose network plays the HTTP API (it prints what it gets and answers `202`, or what the last `PUT /status/<code>` said). The service gets `http` first and Mailpit as the failover from a Compose override; `make run SVC=notification` afterwards restores SMTP only.

```bash
cat > /tmp/n4b.yml <<'YML'
services:
  notification:
    environment:
      MAIL_PROVIDER: http
      MAIL_FAILOVER_PROVIDER: smtp
      MAIL_HTTP_URL: http://mail-sink:9999/v3/mail/send
      MAIL_HTTP_API_KEY: test-key
YML
C="docker compose --project-directory .template/infra -f .template/infra/docker-compose.yml -f /tmp/n4b.yml --profile infra --profile apps"
make run SVC=notification COMPOSE="$C"

cat > /tmp/sink.py <<'PY'
import json
from http.server import BaseHTTPRequestHandler, HTTPServer
status = 202
class H(BaseHTTPRequestHandler):
    def do_PUT(self):
        global status
        status = int(self.path.rsplit('/', 1)[1])
        self.send_response(204)
        self.end_headers()
    def do_POST(self):
        mail = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        print(status, self.headers['Authorization'], mail['personalizations'][0]['to'][0]['email'], '|', mail['subject'], flush=True)
        self.send_response(status)
        if status == 429:
            self.send_header('Retry-After', '20')
        self.end_headers()
    def log_message(self, *args):
        pass
HTTPServer(('0.0.0.0', 9999), H).serve_forever()
PY
NET=$(docker inspect wallpaperhub-mailpit-1 -f '{{range $k,$v := .NetworkSettings.Networks}}{{$k}} {{end}}' | awk '{print $1}')
docker run -d --name mail-sink --network $NET --network-alias mail-sink -p 127.0.0.1:9999:9999 python:3.13-alpine python3 -u -c "$(cat /tmp/sink.py)"
# answer of the fake API: curl -X PUT localhost:9999/status/500   what it got: docker logs mail-sink
```

1. Register a user: the sink has `202 Bearer test-key <address> | <subject>`, Mailpit has nothing.
2. Status `500`, register six users: five calls reach the sink, all six mails are in Mailpit, the log has `went out through the fallback provider smtp` and for the sixth `provider http is passed over`. Status `202`, wait 31 s, register: the sink takes it.
3. Status `429`, `docker stop wallpaperhub-mailpit-1`, register: `again in 20 s`. Status `202`, start Mailpit: `sent ... (attempt 2)` through the sink.
4. Status `422`, register: given up at attempt 1, `$R LLEN queue:email:dead` grows by one, Mailpit has nothing.
5. `timeout 90 $C run --rm --no-deps -e MAIL_HTTP_API_KEY= notification` fails with `the http mail provider needs MAIL_HTTP_API_KEY`.
6. Clean up: `make run SVC=notification; docker rm -f mail-sink`.

### E-mail durability and metrics (N5a)

A mail is tried until it is 24 h old (`notification.mail.give-up-after`); the wait doubles from 10 s up to 15 min (`max-retry-delay`). After that, or at once for a refusal for good, it is on `queue:email:dead` with the reason (`gave up after 24 h: ...`).

```bash
R="docker exec wallpaperhub-redis-notification-1 redis-cli"
$R LLEN queue:email:dead
$R LRANGE queue:email:dead 0 0 | head -c 600; echo               # the newest entry: {job, reason, at}; it holds the address and the text
# put the oldest 100 back (attempt 1, a new 24 h): fix the cause first
docker exec -i wallpaperhub-redis-notification-1 redis-cli --eval /dev/stdin queue:email:dead queue:email:due , $(date +%s%3N) 100 < notification/ops/requeue-dead-mail.lua
$R LLEN queue:email:dead                                         # smaller by the number the script printed
```

To see a give-up without waiting a day: start with `NOTIFICATION_MAIL_GIVE_UP_AFTER=2m` and `NOTIFICATION_MAIL_MAX_RETRY_DELAY=20s` (Compose override, as in "E-mail failover"), stop Mailpit, register a user: the log has `again in 10 s`, `20 s`, `20 s` and after two minutes `is given up (attempt N: gave up after 2 min: ...)`, and `$R LLEN queue:email:dead` is 1. Start Mailpit, run the script: the mail arrives at attempt 1.

Metrics, in Grafana Explore (Prometheus) after `make up-obs` (they need up to 15 s):

```
emails_sent_total{job="notification-service"}                    # by template and status (sent, failed): one count per try
email_queue_depth{job="notification-service"}                    # state="pending" (waiting or being sent) and "dead"
sse_connections_active{job="notification-service"}               # SSE streams and WebSockets together; open one with the stream steps above, then close it
circuit_breaker_state{job="notification-service"}                # name="smtp" and "http" with a failover provider (0 closed, 1 half open, 2 open)
kafka_consumer_lag{job="notification-service"}                   # group="notification", per topic
```

### Weekly digest (N5b)

The digest runs by `notification.digest.cron` (Monday 09:00 UTC); for a test, let it run every minute and look at Mailpit. It needs `make seed` and `make run SVC=catalog` (the seed has published wallpapers) and users that notification knows: alice, admin and the others of the "Inbox, preferences" seed have an inbox or stored preferences; the `n` helper of that section is used below.

```bash
cat > /tmp/n5b.yml <<'YML'
services:
  notification:
    environment:
      DIGEST_CRON: "0 * * * * *"
YML
C="docker compose --project-directory .template/infra -f .template/infra/docker-compose.yml -f /tmp/n5b.yml --profile infra --profile apps"
make run SVC=notification COMPOSE="$C"
R="docker exec wallpaperhub-redis-notification-1 redis-cli"
$R TTL lock:digest                                               # about 3600 after the first minute: the run happened
docker logs wallpaperhub-notification-1 2>&1 | grep 'digest 20' | tail -2   # digest 2026-W52: N users, M mails queued, ...
curl -s localhost:8025/api/v1/messages | python3 -c "import sys,json; [print(m['Subject'], m['To'][0]['Address']) for m in json.load(sys.stdin)['messages']]"
```

- The mail lists up to 5 wallpapers, most favorited first, in the language of the user: erin gets Spanish, grace German, set another with `n erin PUT /notification-preferences ... '{"locale":"de",...}'` as above.
- Only one run per week: the lock lasts an hour and the mail ids carry the week. To run again now: `$R DEL lock:digest` and, to get the same mails again, `$R --scan --pattern 'queue:email:seen:eml_digest_*' | xargs $R DEL`.
- Turn the digest off for a user (`"digest":{"enabled":false}` in the preferences, as in the example above), or the e-mail channel (`"email":false`): he gets no mail at the next run (the report in the log counts him under "turned off").
- A run with `failed` users or without catalog logs `the job digest is incomplete: again in 60 s` and is tried again after 1, 5 and 15 minutes.
- Stop catalog (`docker stop wallpaperhub-catalog-1`) and wait for the next minute: the log has `the digest is skipped: catalog-service does not answer`, no mail, and `circuit_breaker_state{name="catalog"}` shows the breaker after five failed runs.

### Notification: chaos, load and the system flows (N5c)

Needs `make up-obs && make seed` first (the inboxes and preferences of the seed are in `redis-notification`). `make up-chaos` and `make up-load` now start the real notification (they waited for a Prism mock before).

```bash
make up-chaos
make chaos-run S=account-down        # /notifications 200 within 2.5 s: the inbox read does not call account
make chaos-run S=redis-down          # the probe "notifications" expects 503 during the fault (see below)
make chaos-run S=keycloak-down       # notification has no probe here; its keys are cached like everybody's
make chaos C="down notification-smtp"  # the mail worker retries, queue:email:due grows, the inbox and the stream are unaffected
make chaos C=reset
make chaos C="down notification-catalog"   # only the weekly digest cares: it is skipped with a warning, circuit_breaker_state{name="catalog"}
make up-load && make load-smoke      # the inbox journey is now the real notification; budgets: listNotifications p95 250 ms, getNotificationPreferences p95 200 ms
make load-run P=load
make e2e-system                     # (with account, media, catalog and notification running) 20-wallpaper-lifecycle.hurl waits (40 s) for a WALLPAPER_MODERATED entry of alice: the event chain through Kafka
```

What to look at:

- **`redis-down`:** the scenario cuts `*-redis`, which includes `notification-redis`. Redis is the primary database of notification (ADR 0007), not a cache, so the reads of the inbox, the preferences and the stream tickets answer `503 upstream.unavailable` (seen: at most 1.8 s; `spring.data.redis.timeout` is 500 ms), they do not invent an empty inbox. Expected result: every probe is met. The events that arrive meanwhile go to the retry topics; they are processed only if Redis is back within about 35 s (the retries are 5 s and 30 s), after that they are in `<topic>.dlq` and are not processed by themselves; open SSE and WebSocket connections are expected to end (their leases cannot be renewed) and the client reconnects with a new ticket; after `make chaos C=reset` the mail worker and the lag drain by themselves (`email_queue_depth`, `kafka_consumer_lag`).
- **Recovery:** after `make chaos C=reset`, `GET /api/v1/notifications` should be 200 again within a few seconds (Lettuce reconnects and the Pub/Sub listener container of Spring subscribes again).
- **Load:** the first things that can go red are `getNotificationPreferences` (a user without stored preferences makes one gRPC call to account per request, to know the language of the profile) and `listNotifications` for users with the large inboxes of the seed.

## Test coverage

Details: [COVERAGE.md](COVERAGE.md). Unit tests only.

| What | Command |
|---|---|
| tests and coverage of everything | `./mvnw verify`, then `<module>/target/site/jacoco/index.html` |
| the table of all modules | `python3 scripts/coverage-summary.py` (after `verify`) |
| one module | `./mvnw -pl notification -am verify` |
| switch the agent off | `./mvnw verify -Djacoco.skip=true` |
| raise the minimum of a module | `coverage.minimum` in that module's POM (a fraction, 0.55 is 55 %) |

## Security scans

Details and the policy: [SECURITY-SCANNING.md](SECURITY-SCANNING.md). Needs Docker.

| What | Command |
|---|---|
| secrets in the history and Dockerfiles | `make security` |
| only the secrets / only the Dockerfiles | `scripts/security.sh secrets` / `scripts/security.sh dockerfiles` |
| the four images, built here and scanned (vulnerable dependencies and packages) | `make security-images` |
| one image | `scripts/security.sh image wallpaperhub-scan/account:local` |
| a finding that is a made-up value | add it to `.gitleaks.toml` with a description |
| a vulnerability that cannot be fixed now | `.trivyignore.yaml`: id, statement, `expired_at` |

A finding of gitleaks names the file, the line and the rule; the value is hidden on purpose. To see what a rule matched, open the line in the file.

## The template

| What | Command |
|---|---|
| which version is pinned | `cat .template-version` |
| move to a newer tag | edit `.template-version`, `make template-sync`, `make template-check` |
| everything else (`make seed`, `make token`, `make e2e-system`, ...) | `make help`, second list |

## Troubleshooting

| Symptom | Look at |
|---|---|
| `make run` times out | the status it prints: `000` no connection (see `docker logs`), `503` a dependency is missing (Keycloak not up, `make up` first) |
| T1-T3 fail, everything else passes | `docker logs wallpaperhub-alloy-1` (is the endpoint reached), then Grafana Explore; the metric needs up to 15 s (`OTEL_METRIC_EXPORT_INTERVAL`), the check waits 90 s |
| L1 fails with a line that is not JSON | the line is printed by the check: usually a JVM or agent notice; options belong in `docker/entrypoint.sh` |
| the container is `OOMKilled` | the agent needs about 100 MB: raise `mem_limit` of `x-app` in the template, not here |
