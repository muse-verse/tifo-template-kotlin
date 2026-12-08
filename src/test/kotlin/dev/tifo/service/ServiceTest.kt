// SPDX-License-Identifier: MIT-0
package dev.tifo.service

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.TimeUnit

@Serializable
private data class NamePayload(
    val name: String,
)

class ServiceTest {
    private val client: HttpClient =
        HttpClient
            .newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build()

    @Test
    fun validatesStartupSettingsWithoutExposingValues() {
        val defaults = ServiceConfig.load(emptyMap())
        assertEquals(8080, defaults.port)
        assertEquals("info", defaults.logLevel)
        assertEquals("json", defaults.logFormat)

        val custom =
            ServiceConfig.load(
                mapOf(
                    "PORT" to "9000",
                    "HTTP_IDLE_TIMEOUT" to "1500ms",
                    "LOG_LEVEL" to "WARN",
                    "LOG_FORMAT" to "TEXT",
                ),
            )
        assertEquals(9000, custom.port)
        assertEquals(1500L, custom.idleTimeoutMs)
        assertEquals("warn", custom.logLevel)
        assertEquals("text", custom.logFormat)

        val portError =
            assertThrows(ConfigException::class.java) {
                ServiceConfig.load(mapOf("PORT" to "super-secret"))
            }
        assertTrue(portError.message!!.startsWith("PORT "))
        assertFalse(portError.message!!.contains("super-secret"))

        val levelError =
            assertThrows(ConfigException::class.java) {
                ServiceConfig.load(mapOf("LOG_LEVEL" to "super-secret"))
            }
        assertTrue(levelError.message!!.startsWith("LOG_LEVEL "))
        assertFalse(levelError.message!!.contains("super-secret"))

        val headerError =
            assertThrows(ConfigException::class.java) {
                ServiceConfig.load(mapOf("HTTP_READ_HEADER_TIMEOUT" to "20s"))
            }
        assertTrue(headerError.message!!.contains("HTTP_READ_HEADER_TIMEOUT"))
    }

    @Test
    fun servesProbesAndBoundsStreamedBodiesAndErrors() =
        runBlocking {
            val config =
                ServiceConfig.load(
                    mapOf(
                        "LOG_LEVEL" to "error",
                        "HTTP_MAX_BODY_BYTES" to "16",
                    ),
                )
            val logBuffer = StringWriter()
            val service =
                createService(
                    config = config,
                    logOutput = PrintWriter(logBuffer, true),
                    host = "127.0.0.1",
                    portOverride = 0,
                ) {
                    post("/test-body") {
                        call.markMatchedRoute("/test-body")
                        val raw = call.readBoundedBody(config.maxBodyBytes)
                        val payload = Json.decodeFromString(NamePayload.serializer(), raw.toString(StandardCharsets.UTF_8))
                        if (payload.name.isBlank()) {
                            throw InvalidRequestException()
                        }
                        call.respondText("""{"ok":true}""", ContentType.Application.Json, HttpStatusCode.OK)
                    }
                    get("/test-error") {
                        call.markMatchedRoute("/test-error")
                        throw IllegalStateException("internal-secret-value")
                    }
                }

            assertFalse(service.readiness.isReady())
            service.start(wait = false)
            try {
                val base = "http://127.0.0.1:${service.actualPort()}"
                assertTrue(service.readiness.isReady())

                val live = send(HttpRequest.newBuilder(URI.create("$base/healthz")).GET().build())
                assertEquals(200, live.statusCode())
                assertEquals("ok\n", live.body())
                assertEquals("no-store", live.headers().firstValue("cache-control").orElse(""))
                assertEquals("nosniff", live.headers().firstValue("x-content-type-options").orElse(""))

                val headReady =
                    send(HttpRequest.newBuilder(URI.create("$base/readyz")).method("HEAD", HttpRequest.BodyPublishers.noBody()).build())
                assertEquals(200, headReady.statusCode())
                assertEquals("", headReady.body())

                val ready = send(HttpRequest.newBuilder(URI.create("$base/readyz")).GET().build())
                assertEquals(200, ready.statusCode())
                assertEquals("ok\n", ready.body())

                val missing = send(HttpRequest.newBuilder(URI.create("$base/missing")).GET().build())
                assertEquals(404, missing.statusCode())

                val postProbe = send(HttpRequest.newBuilder(URI.create("$base/healthz")).POST(HttpRequest.BodyPublishers.noBody()).build())
                assertEquals(405, postProbe.statusCode())
                assertEquals("GET, HEAD", postProbe.headers().firstValue("allow").orElse(""))

                val invalidJson =
                    send(
                        HttpRequest
                            .newBuilder(URI.create("$base/test-body"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{}"))
                            .build(),
                    )
                assertEquals(400, invalidJson.statusCode())

                val oversized =
                    send(
                        HttpRequest
                            .newBuilder(URI.create("$base/test-body"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("""{"name":"1234567890"}"""))
                            .build(),
                    )
                assertEquals(413, oversized.statusCode())

                val streamed =
                    send(
                        HttpRequest
                            .newBuilder(URI.create("$base/test-body"))
                            .header("Content-Type", "application/json")
                            .POST(
                                HttpRequest.BodyPublishers.ofInputStream {
                                    ByteArrayInputStream("""{"name":"0123456789"}""".toByteArray(StandardCharsets.UTF_8))
                                },
                            ).build(),
                    )
                assertEquals(413, streamed.statusCode())

                val serverError = send(HttpRequest.newBuilder(URI.create("$base/test-error")).GET().build())
                assertEquals(500, serverError.statusCode())
                assertFalse(serverError.body().contains("internal-secret-value"))
                assertTrue(serverError.body().contains("server error"))
                assertTrue(logBuffer.toString().contains("IllegalStateException"))
                assertFalse(logBuffer.toString().contains("internal-secret-value"))
            } finally {
                service.drain()
            }
        }

    @Test
    @Tag("concurrency")
    fun correlatesConcurrentRequestsAndOmitsSensitiveData() =
        runBlocking {
            val config =
                ServiceConfig.load(
                    mapOf(
                        "SERVICE_NAME" to "orders-api",
                        "SERVICE_VERSION" to "1.2.3",
                    ),
                )
            val logBuffer = StringWriter()
            val service =
                createService(
                    config = config,
                    logOutput = PrintWriter(logBuffer, true),
                    host = "127.0.0.1",
                    portOverride = 0,
                )

            service.start(wait = false)
            try {
                val base = "http://127.0.0.1:${service.actualPort()}"
                val firstTask =
                    async {
                        send(
                            HttpRequest
                                .newBuilder(URI.create("$base/healthz?token=super-secret"))
                                .header("X-Request-Id", "test-id")
                                .header("Authorization", "Bearer super-secret")
                                .GET()
                                .build(),
                        )
                    }
                val secondTask =
                    async {
                        send(
                            HttpRequest
                                .newBuilder(URI.create("$base/healthz"))
                                .header("X-Request-Id", "invalid id")
                                .GET()
                                .build(),
                        )
                    }

                val (first, second) = awaitAll(firstTask, secondTask)
                assertEquals("test-id", first.headers().firstValue("x-request-id").orElse(""))
                val generated = second.headers().firstValue("x-request-id").orElse("")
                assertTrue(Regex("^[a-f0-9-]{36}$").matches(generated))

                val rawLogs = logBuffer.toString()
                assertFalse(rawLogs.contains("super-secret"))
                assertFalse(rawLogs.contains("invalid id"))

                val records =
                    rawLogs
                        .lineSequence()
                        .map(String::trim)
                        .filter(String::isNotEmpty)
                        .map { Json.parseToJsonElement(it).jsonObject }
                        .toList()
                val matched = records.single { it["request_id"]?.jsonPrimitive?.content == "test-id" }
                assertEquals("/healthz", matched["route"]?.jsonPrimitive?.content)
                assertEquals("200", matched["status"]?.jsonPrimitive?.content)
                assertEquals("orders-api", matched["service_name"]?.jsonPrimitive?.content)
                assertEquals("1.2.3", matched["service_version"]?.jsonPrimitive?.content)
            } finally {
                service.drain()
            }
        }

    @Test
    @Tag("concurrency")
    fun withdrawsReadinessAndLetsInFlightRequestFinishOnShutdown() =
        runBlocking {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val config =
                ServiceConfig.load(
                    mapOf(
                        "LOG_LEVEL" to "error",
                        "SHUTDOWN_TIMEOUT" to "5s",
                    ),
                )
            val service =
                createService(
                    config = config,
                    logOutput = PrintWriter(StringWriter(), true),
                    host = "127.0.0.1",
                    portOverride = 0,
                ) {
                    get("/test-drain") {
                        call.markMatchedRoute("/test-drain")
                        started.complete(Unit)
                        release.await()
                        call.respondText("finished", ContentType.Text.Plain, HttpStatusCode.OK)
                    }
                }

            service.start(wait = false)
            val base = "http://127.0.0.1:${service.actualPort()}"
            val inFlight =
                client.sendAsync(
                    HttpRequest.newBuilder(URI.create("$base/test-drain")).GET().build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
            try {
                started.await()
                val stopThread = Thread { service.drain() }
                stopThread.start()
                while (service.readiness.isReady()) {
                    Thread.sleep(5)
                }
                assertFalse(service.readiness.isReady())
                release.complete(Unit)
                val response = inFlight.get(5, TimeUnit.SECONDS)
                assertEquals(200, response.statusCode())
                assertEquals("finished", response.body())
                assertEquals("close", response.headers().firstValue("connection").orElse(""))
                // The drain must end when the last request ends, not when the
                // 5s grace period runs out on an idle keep-alive connection.
                stopThread.join(2_000)
                assertFalse(stopThread.isAlive)
            } finally {
                release.complete(Unit)
            }
        }

    @Test
    fun emitsTextLogsWhenConfigured() =
        runBlocking {
            val config = ServiceConfig.load(mapOf("LOG_FORMAT" to "text"))
            val logBuffer = StringWriter()
            val service =
                createService(
                    config = config,
                    logOutput = PrintWriter(logBuffer, true),
                    host = "127.0.0.1",
                    portOverride = 0,
                )

            service.start(wait = false)
            try {
                val base = "http://127.0.0.1:${service.actualPort()}"
                val response = send(HttpRequest.newBuilder(URI.create("$base/healthz")).GET().build())
                assertEquals(200, response.statusCode())
                assertTrue(logBuffer.toString().contains("request completed {"))
            } finally {
                service.drain()
            }
        }

    private fun send(request: HttpRequest): HttpResponse<String> = client.send(request, HttpResponse.BodyHandlers.ofString())
}
