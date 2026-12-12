# syntax=docker/dockerfile:1
# account-service. The build context is the ROOT of this repository (the parent POM, the platform module and contracts/ are needed),
# so the Dockerfile is selected with ACCOUNT_DOCKERFILE=account/Dockerfile (the Makefile sets it).
# Temurin 25.0.5.1+2; Renovate keeps the tags current.
FROM eclipse-temurin:25.0.5.1_2-jdk-noble AS build
WORKDIR /src
COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY platform/pom.xml platform/pom.xml
COPY account/pom.xml account/pom.xml
# every module's POM, or Maven refuses to load the reactor (-pl account builds only account and platform, but reads them all)
COPY media/pom.xml media/pom.xml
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
COPY contracts/proto contracts/proto
COPY platform/src platform/src
COPY account/src account/src
# The cache mount keeps Maven's repository between builds; the wrapper downloads Maven itself (distributionUrl in .mvn/wrapper).
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -ntp -q -pl account -am -DskipTests package

FROM eclipse-temurin:25.0.5.1_2-jre-noble
# No HEALTHCHECK and no Compose healthcheck: the template waits from the host (scripts/wait-ready.sh polls /health/ready on the management port).
COPY --from=build /src/account/target/account.jar /app/app.jar
COPY --from=build /src/target/otel/opentelemetry-javaagent.jar /otel/opentelemetry-javaagent.jar
COPY docker/entrypoint.sh /app/entrypoint.sh
USER 10001:10001
EXPOSE 8080 8081 9090
ENTRYPOINT ["/app/entrypoint.sh"]
