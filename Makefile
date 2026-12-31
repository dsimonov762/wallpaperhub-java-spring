# wallpaperhub-java-spring. Own targets: build and test the Java code, run one service in Docker, keep the template pinned.
# Every other target is the template's (make up, make conformance SVC=account, make e2e-system, make chaos-run, ...): it is
# forwarded to the pinned checkout in .template/ with the service built from THIS repository (docs/adr/0023 of the template).
SHELL := /usr/bin/env bash
.DEFAULT_GOAL := help

TEMPLATE := .template
MVNW := ./mvnw -B -ntp
SVC ?= account
COMPOSE := docker compose --project-directory $(TEMPLATE)/infra -f $(TEMPLATE)/infra/docker-compose.yml --profile infra --profile apps

# What the template's Compose file builds: the root of this repository, and the Dockerfile of each service inside it.
# Only the services that exist here; the others keep their defaults (a Prism mock stands in for them).
export ACCOUNT_DIR := $(CURDIR)
export ACCOUNT_DOCKERFILE := account/Dockerfile
export MEDIA_DIR := $(CURDIR)
export MEDIA_DOCKERFILE := media/Dockerfile
export CATALOG_DIR := $(CURDIR)
export CATALOG_DOCKERFILE := catalog/Dockerfile
export NOTIFICATION_DIR := $(CURDIR)
export NOTIFICATION_DOCKERFILE := notification/Dockerfile

.PHONY: help build test package clean fmt otel-agent security security-images template-sync template-check run dlq-replay up-chaos up-load github-plan github-apply github-check

help: ## this list, then the template's
	@echo "wallpaperhub-java-spring (template pinned to $$(cat .template-version))"
	@grep -E '^[a-z-]+:.*## ' $(firstword $(MAKEFILE_LIST)) | awk -F':.*## ' '{printf "  %-16s %s\n", $$1, $$2}'
	@echo; echo "Everything else is forwarded to the template; its targets:"
	@scripts/template.sh ensure && $(MAKE) --no-print-directory -C $(TEMPLATE) help

build: ## compile and run every test (./mvnw verify); fails when a test was skipped (no Docker), see scripts/no-skipped.sh
	@scripts/check-docker-ports.sh
	$(MVNW) verify
	@scripts/no-skipped.sh

test: ## unit tests only; fails when a test was skipped (no Docker), see scripts/no-skipped.sh
	@scripts/check-docker-ports.sh
	$(MVNW) test
	@scripts/no-skipped.sh

package: ## jars without tests
	$(MVNW) -DskipTests package

clean: ## remove target/ folders
	$(MVNW) clean

fmt: ## format the Java code (Spotless, palantir-java-format); `make build` fails on unformatted code
	$(MVNW) spotless:apply

otel-agent: ## download the OpenTelemetry Java agent to target/otel/ (to run a service in the IDE with telemetry: docs/CHEATSHEET.md)
	$(MVNW) -N dependency:copy
	@echo "VM option for the IDE: -javaagent:$(CURDIR)/target/otel/opentelemetry-javaagent.jar"

security: ## scan for secrets (whole git history, gitleaks) and for vulnerable dependencies and Dockerfile problems (Trivy); needs Docker, see docs/SECURITY-SCANNING.md
	scripts/security.sh all

security-images: ## build the four images and scan them with Trivy (slow: four Maven builds in Docker)
	@set -e; for s in account media catalog notification; do \
	  docker build --file $$s/Dockerfile --tag wallpaperhub-scan/$$s:local . ; \
	  scripts/security.sh image wallpaperhub-scan/$$s:local ; \
	done

template-sync: ## fetch the pinned template and refresh contracts/
	scripts/template.sh sync

template-check: ## contracts/ is identical to the pinned template
	scripts/template.sh check

run: ## build the image of SVC (account, media or catalog; default account), start it with the infrastructure running (make up first) and wait for /health/ready
	@scripts/template.sh ensure
	$(COMPOSE) up -d --build --no-deps $(SVC)
	bash $(TEMPLATE)/scripts/wait-healthy.sh 300
	bash $(TEMPLATE)/scripts/wait-ready.sh $(SVC) 180

# The dead letters of a topic, listed or handed back to <topic>.retry.1 (platform's DlqReplay, docs/CHEATSHEET.md "Dead letters"). It runs inside the
# container of the service whose consumer group failed, because that container has the broker address (PropertiesLauncher starts a class of the jar other
# than the application; JAVA_TOOL_OPTIONS is dropped so that the JVM does not announce it).
dlq-replay: ## list the dead letters of a topic, or with --replay hand them back: make dlq-replay SVC=notification ARGS="--topic account.user.registered.v1 [--group notification] [--replay]"
	@scripts/template.sh ensure
	$(COMPOSE) exec -T $(SVC) env -u JAVA_TOOL_OPTIONS java -Xmx96m -XX:+ExitOnOutOfMemoryError --enable-native-access=ALL-UNNAMED -cp /app/app.jar -Dlogback.configurationFile=logback-dlq-replay.xml -Dloader.main=dev.wallpaperhub.platform.kafka.consumer.DlqReplay org.springframework.boot.loader.launch.PropertiesLauncher $(ARGS)

# The template's up-chaos starts all four services of the template (profile apps), and its Makefile does not know how this repository builds them.
# This one starts the real account, media, catalog and notification (built from this repository, since WP-S4 N5c; before that a Prism mock stood
# in for notification) and the gateway behind Toxiproxy. Every service is started with --no-deps: naming `account` switches the profile apps
# on, and compose would then also start account-mock, media-mock, catalog-mock and notification-mock, which answer to the same service names.
# Needs `make up` or `make up-obs` first (the infrastructure and the schemas), and `make seed` for the rows of alice, her avatar and the wallpapers.
CHAOS_COMPOSE := docker compose --project-directory $(TEMPLATE)/infra -f $(TEMPLATE)/infra/docker-compose.yml -f $(TEMPLATE)/infra/docker-compose.chaos.yml --profile infra

up-chaos: ## account, media, catalog and notification (real) and the gateway behind Toxiproxy; then: make chaos-run S=elasticsearch-down
	@scripts/template.sh ensure
	@$(MAKE) --no-print-directory -C $(TEMPLATE) env
	$(CHAOS_COMPOSE) up -d --no-deps toxiproxy
	$(CHAOS_COMPOSE) up -d --build --no-deps account media catalog notification gateway
	bash $(TEMPLATE)/scripts/wait-healthy.sh 600
	bash $(TEMPLATE)/scripts/wait-ready.sh account 180
	bash $(TEMPLATE)/scripts/wait-ready.sh media 180
	bash $(TEMPLATE)/scripts/wait-ready.sh catalog 180
	bash $(TEMPLATE)/scripts/wait-ready.sh notification 180
	@echo "Toxiproxy API: http://localhost:$${PORT_TOXIPROXY:-8474}   try: make chaos-run S=elasticsearch-down   (a service with direct connections again: make run SVC=catalog)"

# The template's up-load has the same problem as its up-chaos (it builds all four services), so this one is the same recipe as up-chaos
# with the load-test overlay: real account, media, catalog and notification, and the gateway with the rate limits of
# its Envoy file multiplied (scripts/loadtest-gateway.py of the template writes infra/loadtest/envoy.generated.yaml, which the overlay mounts).
# Since WP-S4 N5c the inbox journey measures the real notification (its Redis, `redis-notification`, is filled by `make seed`); before that
# a Prism mock answered with fixed examples. Since WP-S3 C7d the journeys run without SKIP=collections.
# Needs `make up` or `make up-obs` first, then `make seed` (the users of the journeys) and `make load-data` (the pictures of `uploads`).
LOAD_COMPOSE := docker compose --project-directory $(TEMPLATE)/infra -f $(TEMPLATE)/infra/docker-compose.yml -f $(TEMPLATE)/infra/docker-compose.loadtest.yml --profile infra

up-load: ## account, media, catalog and notification (real) and the gateway with raised rate limits; then: make load-run P=uploads
	@scripts/template.sh ensure
	@$(MAKE) --no-print-directory -C $(TEMPLATE) env
	cd $(TEMPLATE) && { [ -d .venv-validate ] || python3 -m venv .venv-validate; } && .venv-validate/bin/pip install -q -r scripts/validate/requirements.txt && .venv-validate/bin/python scripts/loadtest-gateway.py --factor $(or $(LOAD_RL_FACTOR),100)
	$(LOAD_COMPOSE) up -d --build --no-deps account media catalog notification gateway
	bash $(TEMPLATE)/scripts/wait-healthy.sh 600
	bash $(TEMPLATE)/scripts/wait-ready.sh account 180
	bash $(TEMPLATE)/scripts/wait-ready.sh media 180
	bash $(TEMPLATE)/scripts/wait-ready.sh catalog 180
	bash $(TEMPLATE)/scripts/wait-ready.sh notification 180
	@echo "gateway with raised rate limits. Pictures for the upload profile: make load-data N=200. Then: make load-run P=smoke | uploads | load   (production limits again: make run SVC=account)"

github-plan: ## print the repository settings that github-apply would send
	python3 scripts/github-setup.py apply --dry-run

github-apply: ## apply .github/repository.json, rulesets and labels to the GitHub repository
	python3 scripts/github-setup.py apply

github-check: ## the settings files are consistent with the workflow (offline)
	python3 scripts/github-setup.py check

# Anything else: the template's target, run in .template/ (command-line variables such as SVC= and ARGS= are passed on).
.DEFAULT:
	@scripts/template.sh ensure
	@$(MAKE) --no-print-directory -C $(TEMPLATE) $@
