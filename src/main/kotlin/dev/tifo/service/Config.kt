// SPDX-License-Identifier: MIT-0
package dev.tifo.service

class ConfigException(
    message: String,
) : RuntimeException(message)

data class ServiceConfig(
    val port: Int,
    val logLevel: String,
    val logFormat: String,
    val name: String,
    val version: String,
    val shutdownTimeoutMs: Long,
    val headerTimeoutMs: Long,
    val readTimeoutMs: Long,
    val writeTimeoutMs: Long,
    val idleTimeoutMs: Long,
    val maxHeaderBytes: Int,
    val maxBodyBytes: Long,
) {
    companion object {
        private val allowedLevels = listOf("debug", "info", "warn", "error")
        private val allowedFormats = listOf("json", "text")
        private val digitsRegex = Regex("^\\d+$")
        private val durationRegex = Regex("^(\\d+)(ms|s|m)$")
        private const val MAX_DURATION_MS = 2_147_483_647L

        fun fromEnvironment(): ServiceConfig = load(System.getenv())

        fun load(env: Map<String, String?>): ServiceConfig {
            val headerTimeoutMs = parseDuration(env, "HTTP_READ_HEADER_TIMEOUT", 5_000L)
            val readTimeoutMs = parseDuration(env, "HTTP_READ_TIMEOUT", 15_000L)
            if (headerTimeoutMs > readTimeoutMs) {
                throw ConfigException("HTTP_READ_HEADER_TIMEOUT must not exceed HTTP_READ_TIMEOUT")
            }

            return ServiceConfig(
                port = parseLong(env, "PORT", 8080L, 65_535L).toInt(),
                logLevel = parseChoice(env, "LOG_LEVEL", "info", allowedLevels),
                logFormat = parseChoice(env, "LOG_FORMAT", "json", allowedFormats),
                name = nonEmpty(env, "SERVICE_NAME", "service"),
                version = nonEmpty(env, "SERVICE_VERSION", "0.0.0-dev"),
                shutdownTimeoutMs = parseDuration(env, "SHUTDOWN_TIMEOUT", 10_000L),
                headerTimeoutMs = headerTimeoutMs,
                readTimeoutMs = readTimeoutMs,
                writeTimeoutMs = parseDuration(env, "HTTP_WRITE_TIMEOUT", 30_000L),
                idleTimeoutMs = parseDuration(env, "HTTP_IDLE_TIMEOUT", 60_000L),
                maxHeaderBytes = parseLong(env, "HTTP_MAX_HEADER_BYTES", 16_384L, 1_048_576L).toInt(),
                maxBodyBytes = parseLong(env, "HTTP_MAX_BODY_BYTES", 1_048_576L, 2_147_483_647L),
            )
        }

        private fun nonEmpty(
            env: Map<String, String?>,
            name: String,
            fallback: String,
        ): String {
            val raw = env[name]
            return if (raw.isNullOrEmpty()) fallback else raw
        }

        private fun parseLong(
            env: Map<String, String?>,
            name: String,
            fallback: Long,
            max: Long,
        ): Long {
            val raw = env[name]
            if (raw.isNullOrEmpty()) {
                return fallback
            }
            val parsed = if (digitsRegex.matches(raw)) raw.toLongOrNull() else null
            if (parsed == null || parsed < 1L || parsed > max) {
                throw ConfigException("$name must be an integer from 1 to $max")
            }
            return parsed
        }

        private fun parseDuration(
            env: Map<String, String?>,
            name: String,
            fallback: Long,
        ): Long {
            val raw = env[name]
            if (raw.isNullOrEmpty()) {
                return fallback
            }
            val match =
                durationRegex.matchEntire(raw)
                    ?: throw ConfigException("$name must be a positive duration, such as 10s")
            val amount =
                match.groupValues[1].toLongOrNull()
                    ?: throw ConfigException("$name must be a positive duration, such as 10s")
            if (amount < 1L) {
                throw ConfigException("$name must be a positive duration, such as 10s")
            }
            val multiplier =
                when (match.groupValues[2]) {
                    "m" -> 60_000L
                    "s" -> 1_000L
                    else -> 1L
                }
            if (amount > MAX_DURATION_MS / multiplier) {
                throw ConfigException("$name must be a positive duration, such as 10s")
            }
            return amount * multiplier
        }

        private fun parseChoice(
            env: Map<String, String?>,
            name: String,
            fallback: String,
            options: List<String>,
        ): String {
            val raw = env[name]
            if (raw.isNullOrEmpty()) {
                return fallback
            }
            val lower = raw.lowercase()
            return options.firstOrNull { it == lower }
                ?: throw ConfigException("$name must be one of: ${options.joinToString(", ")}")
        }
    }
}
