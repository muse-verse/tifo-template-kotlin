# syntax=docker/dockerfile:1
# SPDX-License-Identifier: MIT-0
FROM eclipse-temurin:25.0.5_8-jdk-noble@sha256:3c35c595580ae3342eb34e5832e8e516ded8e767efa4a5fe61b8644d44847b8e AS build
WORKDIR /src
ARG VERSION=0.0.0-dev
COPY gradlew gradle.properties settings.gradle.kts build.gradle.kts gradle.lockfile ./
COPY gradle/ gradle/
COPY src/ src/
RUN --mount=type=cache,target=/root/.gradle ./gradlew --no-daemon -PserviceVersion="${VERSION}" installDist

FROM eclipse-temurin:25.0.5_8-jre-noble@sha256:23481dc33a759b79d62814ceb1ec27a0d1a84da9d7aab0609577427176fbb1b7
ARG VERSION=0.0.0-dev
WORKDIR /app
COPY --from=build --chown=10001:10001 /src/build/install/service/lib/ ./lib/
ENV SERVICE_VERSION="${VERSION}"
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-cp", "/app/lib/*", "dev.tifo.service.MainKt"]
