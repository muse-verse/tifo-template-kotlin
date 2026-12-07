# syntax=docker/dockerfile:1
# SPDX-License-Identifier: MIT-0
FROM eclipse-temurin:26.0.2.1_1-jdk-noble@sha256:9c0e8eddecccc0d5679b317b0c90fa7103ad25cae33df1c00280675eb681c7f8 AS build
WORKDIR /src
ARG VERSION=0.0.0-dev
COPY gradlew gradle.properties settings.gradle.kts build.gradle.kts gradle.lockfile ./
COPY gradle/ gradle/
COPY src/ src/
RUN --mount=type=cache,target=/root/.gradle ./gradlew --no-daemon -PserviceVersion="${VERSION}" installDist

FROM eclipse-temurin:26.0.2.1_1-jre-noble@sha256:adfd44c114916dc79fa9a24087fbac34252096edb9892d1c2d9d82db3f8947b3
ARG VERSION=0.0.0-dev
WORKDIR /app
COPY --from=build --chown=10001:10001 /src/build/install/service/lib/ ./lib/
ENV SERVICE_VERSION="${VERSION}"
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-cp", "/app/lib/*", "dev.tifo.service.MainKt"]
