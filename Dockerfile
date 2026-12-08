# syntax=docker/dockerfile:1
# SPDX-License-Identifier: MIT-0
FROM eclipse-temurin:25.0.5.1_2-jdk-noble@sha256:e1a6ad3d4280bd8c0e501c240b51c85534caf2322a2ae9156fc64ed263f3892f AS build
WORKDIR /src
ARG VERSION=0.0.0-dev
COPY gradlew gradle.properties settings.gradle.kts build.gradle.kts gradle.lockfile ./
COPY gradle/ gradle/
COPY src/ src/
RUN --mount=type=cache,target=/root/.gradle ./gradlew --no-daemon -PserviceVersion="${VERSION}" installDist

FROM eclipse-temurin:25.0.5.1_2-jre-noble@sha256:22979b66470fe2b26bfe2716793388ddcc131cc6965772f1d0383c8154138fdd
ARG VERSION=0.0.0-dev
WORKDIR /app
COPY --from=build --chown=10001:10001 /src/build/install/service/lib/ ./lib/
ENV SERVICE_VERSION="${VERSION}"
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-cp", "/app/lib/*", "dev.tifo.service.MainKt"]
