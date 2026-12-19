package dev.knotkt.deg26.server

import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty

fun main() {
    val port = System.getenv("DEG26_PORT")?.toIntOrNull() ?: 8080
    val host = System.getenv("DEG26_HOST")?.takeIf { it.isNotBlank() } ?: "0.0.0.0"
    val components = createDefaultDeg26Components()

    embeddedServer(Netty, port = port, host = host) {
        configureDeg26Server(components)
    }.start(wait = true)
}
