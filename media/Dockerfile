# syntax=docker/dockerfile:1
# media-service. The build context is the ROOT of this repository (the parent POM, the platform module and contracts/ are needed),
# so the Dockerfile is selected with MEDIA_DOCKERFILE=media/Dockerfile (the Makefile sets it).
# Temurin 25.0.5.1+2; Renovate keeps the tags current.
FROM eclipse-temurin:25.0.5.1_2-jdk-noble AS build
WORKDIR /src
COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY platform/pom.xml platform/pom.xml
COPY media/pom.xml media/pom.xml
# every module's POM, or Maven refuses to load the reactor (-pl media builds only media and platform, but reads them all)
COPY account/pom.xml account/pom.xml
COPY catalog/pom.xml catalog/pom.xml
# The OpenTelemetry Java agent (version: a property of the root POM) in its own layer: a code change does not download it again.
# Maven Central answers 429 (too many requests) to the shared addresses of CI runners from time to time, and the wrapper downloads Maven with a
# plain Java download that never tries again: this first step is only downloads, so it is tried again with a longer pause each time.
RUN --mount=type=cache,target=/root/.m2 \
    for attempt in 1 2 3 4 5; do \
        ./mvnw -B -ntp -q -N dependency:copy && exit 0; \
        echo "mvnw failed (attempt $attempt of 5), trying again" >&2; \
        sleep $((attempt * 20)); \
    done; \
    exit 1
COPY contracts/i18n contracts/i18n
COPY platform/src platform/src
COPY media/src media/src
# The cache mount keeps Maven's repository between builds; the wrapper downloads Maven itself (distributionUrl in .mvn/wrapper).
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -ntp -q -pl media -am -DskipTests package

FROM eclipse-temurin:25.0.5.1_2-jre-noble
# libvips decodes and encodes the pictures (JPEG, PNG, WebP, AVIF; WP-S2 increment 3, docs/STATUS.md): the pipeline runs the vips command line tools.
# Ubuntu's package, so Renovate has nothing to pin here and the version is the one of the base image's release.
RUN apt-get update \
    && apt-get install -y --no-install-recommends libvips-tools \
    && rm -rf /var/lib/apt/lists/*
# No HEALTHCHECK and no Compose healthcheck: the template waits from the host (scripts/wait-ready.sh polls /health/ready on the management port).
COPY --from=build /src/media/target/media.jar /app/app.jar
COPY --from=build /src/target/otel/opentelemetry-javaagent.jar /otel/opentelemetry-javaagent.jar
COPY docker/entrypoint.sh /app/entrypoint.sh
USER 10001:10001
EXPOSE 8080 8081
ENTRYPOINT ["/app/entrypoint.sh"]
