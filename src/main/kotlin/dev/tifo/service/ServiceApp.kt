// SPDX-License-Identifier: MIT-0
package dev.tifo.service

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationStarted
import io.ktor.server.application.ApplicationStopping
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.contentLength
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.Routing
import io.ktor.server.routing.get
import io.ktor.server.routing.head
import io.ktor.server.routing.routing
import io.ktor.util.AttributeKey
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.PrintWriter
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class BodyTooLargeException : RuntimeException("request body too large")

class InvalidRequestException(
    message: String = "invalid request",
) : RuntimeException(message)

class ReadinessState {
    private val accepting = AtomicBoolean(false)
    private val draining = AtomicBoolean(false)

    fun isReady(): Boolean = accepting.get() && !draining.get()

    fun isDraining(): Boolean = draining.get()

    fun markReady() {
        if (!draining.get()) {
            accepting.set(true)
        }
    }

    fun beginDrain() {
        draining.set(true)
        accepting.set(false)
    }
}

@Serializable
data class ErrorResponse(
    val error: String,
)

private val requestIdKey = AttributeKey<String>("tifo.request_id")
private val requestStartKey = AttributeKey<Long>("tifo.request_start")
private val matchedRouteKey = AttributeKey<String>("tifo.matched_route")
private val requestIdRegex = Regex("^[a-zA-Z0-9_.-]{1,128}$")
private val probeContentType = ContentType.parse("text/plain; charset=utf-8")
private val jsonContentType = ContentType.parse("application/json; charset=utf-8")

suspend fun ApplicationCall.readBoundedBody(maxBytes: Long): ByteArray {
    val declared = request.contentLength()
    if (declared != null && declared > maxBytes) {
        throw BodyTooLargeException()
    }
    val channel = receiveChannel()
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    var total = 0L
    while (!channel.isClosedForRead) {
        val read = channel.readAvailable(buffer, 0, buffer.size)
        if (read <= 0) {
            break
        }
        total += read
        if (total > maxBytes) {
            throw BodyTooLargeException()
        }
        output.write(buffer, 0, read)
    }
    return output.toByteArray()
}

class RunningService(
    val server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>,
    val readiness: ReadinessState,
    private val config: ServiceConfig,
) {
    fun start(wait: Boolean = false) {
        server.start(wait = wait)
    }

    suspend fun actualPort(): Int =
        server.engine
            .resolvedConnectors()
            .first()
            .port

    fun drain() {
        readiness.beginDrain()
        server.stop(
            gracePeriodMillis = config.shutdownTimeoutMs,
            timeoutMillis = config.shutdownTimeoutMs,
        )
    }
}

fun createService(
    config: ServiceConfig,
    logOutput: PrintWriter = PrintWriter(System.out, true),
    host: String = "0.0.0.0",
    portOverride: Int? = null,
    extraRoutes: (Routing.() -> Unit)? = null,
): RunningService {
    val readiness = ReadinessState()
    val logger = ServiceLogger(config, logOutput)

    val server =
        embeddedServer(
            factory = CIO,
            configure = {
                connector {
                    this.host = host
                    this.port = portOverride ?: config.port
                }
                connectionIdleTimeoutSeconds = ((config.idleTimeoutMs + 999L) / 1000L).toInt().coerceAtLeast(1)
                shutdownGracePeriod = config.shutdownTimeoutMs
                shutdownTimeout = config.shutdownTimeoutMs
            },
            module = {
                configureService(config, readiness, logger, extraRoutes)
            },
        )

    return RunningService(server, readiness, config)
}

fun Application.configureService(
    config: ServiceConfig,
    readiness: ReadinessState,
    logger: ServiceLogger,
    extraRoutes: (Routing.() -> Unit)? = null,
) {
    monitor.subscribe(ApplicationStarted) {
        readiness.markReady()
    }
    monitor.subscribe(ApplicationStopping) {
        readiness.beginDrain()
    }

    val requestGuardPlugin =
        createApplicationPlugin(name = "TifoRequestGuard") {
            onCall { call ->
                val startNanos = System.nanoTime()
                val rawId = call.request.headers["X-Request-Id"]
                val requestId =
                    if (!rawId.isNullOrEmpty() && requestIdRegex.matches(rawId)) {
                        rawId
                    } else {
                        UUID.randomUUID().toString()
                    }
                call.attributes.put(requestIdKey, requestId)
                call.attributes.put(requestStartKey, startNanos)
                call.response.header("X-Request-Id", requestId)
                call.response.header("X-Content-Type-Options", "nosniff")

                val path = call.request.path()
                if (readiness.isDraining() && path != "/healthz" && path != "/readyz") {
                    call.respondJsonError(HttpStatusCode.ServiceUnavailable, "server is shutting down")
                    return@onCall
                }

                val declaredLength = call.request.contentLength()
                if (declaredLength != null && declaredLength > config.maxBodyBytes) {
                    call.respondJsonError(HttpStatusCode.PayloadTooLarge, "request body too large")
                    return@onCall
                }
            }
            onCallRespond { call ->
                // Close keep-alive connections during a drain, so the server
                // stops when the last request ends instead of at the grace limit.
                if (readiness.isDraining()) {
                    call.response.header(HttpHeaders.Connection, "close")
                }
                val startNanos = call.attributes.getOrNull(requestStartKey) ?: return@onCallRespond
                val requestId = call.attributes.getOrNull(requestIdKey) ?: "unknown"
                val route = call.attributes.getOrNull(matchedRouteKey) ?: "unmatched"
                val status = call.response.status()?.value ?: 200
                val durationMs = (System.nanoTime() - startNanos) / 1_000_000.0
                logger.logRequestCompleted(requestId, route, status, durationMs)
            }
        }

    install(requestGuardPlugin)

    install(StatusPages) {
        exception<BodyTooLargeException> { call, _ ->
            call.respondJsonError(HttpStatusCode.PayloadTooLarge, "request body too large")
        }
        exception<InvalidRequestException> { call, _ ->
            call.respondJsonError(HttpStatusCode.BadRequest, "invalid request")
        }
        exception<SerializationException> { call, _ ->
            call.respondJsonError(HttpStatusCode.BadRequest, "invalid request")
        }
        exception<Throwable> { call, cause ->
            val requestId = call.attributes.getOrNull(requestIdKey) ?: "unknown"
            logger.logRequestFailed(requestId, cause::class.simpleName ?: "Throwable")
            call.respondJsonError(HttpStatusCode.InternalServerError, "server error")
        }
        status(HttpStatusCode.NotFound) { call, _ ->
            val path = call.request.path()
            if (path == "/healthz" || path == "/readyz") {
                call.response.header(HttpHeaders.Allow, "GET, HEAD")
                call.respondJsonError(HttpStatusCode.MethodNotAllowed, "method not allowed")
            } else {
                call.respondJsonError(HttpStatusCode.NotFound, "not found")
            }
        }
        status(HttpStatusCode.MethodNotAllowed) { call, _ ->
            val path = call.request.path()
            if (path == "/healthz" || path == "/readyz") {
                call.response.header(HttpHeaders.Allow, "GET, HEAD")
            }
            call.respondJsonError(HttpStatusCode.MethodNotAllowed, "method not allowed")
        }
    }

    routing {
        probeRoute("/healthz") { call ->
            call.respondProbe(HttpStatusCode.OK, "ok\n")
        }
        probeRoute("/readyz") { call ->
            if (readiness.isReady()) {
                call.respondProbe(HttpStatusCode.OK, "ok\n")
            } else {
                call.respondProbe(HttpStatusCode.ServiceUnavailable, "not ready\n")
            }
        }
        extraRoutes?.invoke(this)
    }
}

private fun Route.probeRoute(
    path: String,
    handler: suspend (ApplicationCall) -> Unit,
) {
    get(path) {
        call.attributes.put(matchedRouteKey, path)
        handler(call)
    }
    head(path) {
        call.attributes.put(matchedRouteKey, path)
        handler(call)
    }
}

suspend fun ApplicationCall.withWriteDeadline(
    config: ServiceConfig,
    block: suspend () -> Unit,
) {
    withTimeout(config.writeTimeoutMs) {
        block()
    }
}

fun ApplicationCall.markMatchedRoute(pattern: String) {
    attributes.put(matchedRouteKey, pattern)
}

private suspend fun ApplicationCall.respondProbe(
    status: HttpStatusCode,
    body: String,
) {
    response.header(HttpHeaders.CacheControl, "no-store")
    if (request.httpMethod == HttpMethod.Head) {
        respondBytes(ByteArray(0), probeContentType, status)
    } else {
        respondText(body, probeContentType, status)
    }
}

private suspend fun ApplicationCall.respondJsonError(
    status: HttpStatusCode,
    message: String,
) {
    val body = Json.encodeToString(ErrorResponse.serializer(), ErrorResponse(message))
    respondText(body, jsonContentType, status)
}
