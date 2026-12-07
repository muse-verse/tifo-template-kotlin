// SPDX-License-Identifier: MIT-0
package dev.tifo.service

import kotlin.system.exitProcess

fun main() {
    val config =
        try {
            ServiceConfig.fromEnvironment()
        } catch (ex: ConfigException) {
            System.err.println(ex.message)
            exitProcess(1)
        }

    val service = createService(config)
    Runtime.getRuntime().addShutdownHook(
        Thread {
            service.drain()
        },
    )
    service.start(wait = true)
}
