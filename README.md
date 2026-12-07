<!-- SPDX-License-Identifier: MIT-0 -->

# Tifo Kotlin service template

A small Ktor CIO HTTP service on Kotlin 2.5 and JDK 25 LTS with Gradle dependency locking, strict compiler warnings, and the shared Tifo runtime, CI, and container contract. The starter runs without external services. The template is private, so your GitHub credentials need access to it and permission to create the destination repository.

## Start a service

```sh
tifo init --owner YOUR_ORG --name orders-api --template kotlin --dir ./orders-api
cd orders-api
make setup
make run
```

Use Temurin JDK 25 LTS (`25.0.5+8.0.LTS`) and the checked-in Gradle wrapper (`./gradlew`, Gradle `9.9.3`, SHA-256 verified in `gradle/wrapper/gradle-wrapper.properties`). The Make targets use GNU Make and standard Unix tools on Linux, macOS, or WSL2. On other platforms run the same wrapper tasks, starting with `./gradlew installDist` and `./gradlew run`. Docker and network access are required for image builds and security scans. For an existing Gradle or Maven Kotlin app, run Tifo from its clone with `--on-existing adopt`.

The starter uses a Gradle version catalog (`gradle/libs.versions.toml`) and locks every configuration in `gradle.lockfile`. After initialization, update `group` in `build.gradle.kts` and rename the package under `src/main/kotlin` and `src/test/kotlin` to match your organization.

## Runtime contract

`GET /healthz` returns `200` and `ok\n`. `GET /readyz` returns the same response while accepting traffic, and `503` with `not ready\n` before startup completes or once shutdown begins. Both responses are plain text and disable caching. On SIGTERM the application withdraws readiness, rejects new non-probe requests with `503`, and drains active requests within `SHUTDOWN_TIMEOUT`.

See [the environment example](.env.example) for configuration. `PORT` defaults to 8080 and Ktor CIO binds to all interfaces. Duration values are positive integers with an `ms`, `s`, or `m` suffix. Idle connection, body size, and coroutine write deadline limits bound incoming traffic. Handlers that call downstream services should respect coroutine cancellation inside `withWriteDeadline`. The service validates configuration before listening and names invalid settings without exposing their values.

The default JSON logs go to stdout with service name, version, request ID, route pattern, status, and duration. The logger omits raw URLs, query strings, authorization headers, and request bodies. Extend the app in `src/main/kotlin/dev/tifo/service/ServiceApp.kt` and read request bodies with `readBoundedBody` before decoding with `kotlinx.serialization`. Keep deployment and organization policy in Tifo or in your deployment environment.

## Checks and releases

`make help` lists the developer commands. `make check` runs Spotless (`ktlint`), strict Kotlin compilation (`allWarningsAsErrors`), JUnit tests, and Kover XML coverage. `make test-concurrency` covers concurrent requests and graceful shutdown.

Use `make docker-build docker-test` to test the non-root container (`10001:10001`) with a read-only root filesystem and `/tmp` tmpfs. Run `make security` to scan workflows, source, and the built image with bundled JAR dependencies. Dependabot opens reviewed updates for Gradle, Actions, and base image pins. Update the JDK pin and Docker digests together.

In a generated repository, a `vMAJOR.MINOR.PATCH` tag on a commit reachable from the default branch triggers a release. It scans the OCI image before publishing the same artifact to GHCR. The release includes version and commit tags, SBOM, provenance, and the image digest. Publishing uses that repository's Actions token. The starter repository itself does not publish images.
