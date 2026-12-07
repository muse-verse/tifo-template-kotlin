// SPDX-License-Identifier: MIT-0
package dev.tifo.service

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.io.PrintWriter
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.round

class ServiceLogger(
    private val config: ServiceConfig,
    private val output: PrintWriter = PrintWriter(System.out, true),
) {
    private val minRank = levelRank(config.logLevel)
    private val lock = Any()

    fun logRequestCompleted(
        requestId: String,
        route: String,
        status: Int,
        durationMs: Double,
    ) {
        if (levelRank("info") < minRank) {
            return
        }
        val rounded = round(durationMs * 1000.0) / 1000.0
        writeRecord("info", "request completed") {
            put("request_id", JsonPrimitive(requestId))
            put("route", JsonPrimitive(route))
            put("status", JsonPrimitive(status))
            put("duration_ms", JsonPrimitive(rounded))
        }
    }

    fun logRequestFailed(
        requestId: String,
        errorType: String,
    ) {
        if (levelRank("error") < minRank) {
            return
        }
        writeRecord("error", "request failed") {
            put("request_id", JsonPrimitive(requestId))
            put("error_type", JsonPrimitive(errorType))
        }
    }

    private fun writeRecord(
        level: String,
        message: String,
        extra: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit,
    ) {
        val timestamp = formatter.format(Instant.now())
        val payload: JsonObject =
            buildJsonObject {
                put("time", JsonPrimitive(timestamp))
                put("level", JsonPrimitive(level))
                put("service_name", JsonPrimitive(config.name))
                put("service_version", JsonPrimitive(config.version))
                if (config.logFormat != "text") {
                    put("msg", JsonPrimitive(message))
                }
                extra()
            }
        val json = Json.encodeToString(JsonObject.serializer(), payload)
        val line = if (config.logFormat == "text") "$message $json" else json
        synchronized(lock) {
            output.println(line)
            output.flush()
        }
    }

    companion object {
        private val formatter: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT).withZone(ZoneOffset.UTC)

        private fun levelRank(level: String): Int =
            when (level) {
                "debug" -> 0
                "info" -> 1
                "warn" -> 2
                "error" -> 3
                else -> 1
            }
    }
}
