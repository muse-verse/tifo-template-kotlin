# SPDX-License-Identifier: MIT-0
.DEFAULT_GOAL := help
IMAGE ?= tifo-kotlin:local
.PHONY: help setup run build fmt fmt-check lint test test-concurrency coverage security check docker-build docker-test clean
help: ## List developer commands.
	@awk 'BEGIN {FS=":.*## "}; /^[a-z-]+:.*## / {printf "%-18s %s\n", $$1, $$2}' $(MAKEFILE_LIST)
setup: ## Resolve exact dependencies against gradle.lockfile.
	./gradlew --no-daemon dependencies --configuration runtimeClasspath --configuration testRuntimeClasspath >/dev/null
run: build ## Start the service.
	./gradlew --no-daemon run
build: ## Compile Kotlin and package the application distribution.
	./gradlew --no-daemon installDist
fmt: ## Apply ktlint formatting with Spotless.
	./gradlew --no-daemon spotlessApply
fmt-check: ## Check formatting without writing files.
	./gradlew --no-daemon spotlessCheck
lint: ## Compile with Kotlin allWarningsAsErrors and verify formatting.
	./gradlew --no-daemon spotlessCheck compileKotlin compileTestKotlin
test: ## Run the JUnit test suite.
	./gradlew --no-daemon test
test-concurrency: ## Test concurrent requests and graceful shutdown.
	./gradlew --no-daemon testConcurrency
coverage: ## Run tests and generate the Kover XML coverage report.
	./gradlew --no-daemon koverXmlReport
security: ## Audit source, workflows, and the built container image.
	./scripts/security repo
	$(MAKE) docker-build
	./scripts/security image "$(IMAGE)"
check: fmt-check coverage ## Run formatting, strict compilation, tests, and Kover coverage.
docker-build: ## Build the non-root JRE runtime image.
	docker build --tag "$(IMAGE)" .
docker-test: ## Smoke-test the non-root, read-only container.
	./scripts/container-test "$(IMAGE)"
clean: ## Remove build, coverage, and scan outputs.
	rm -rf build target coverage
