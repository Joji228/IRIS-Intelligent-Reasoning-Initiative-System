package dev.iris.app.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.ServerSocket

/**
 * Where the phone's browser comes back to after Google's sign-in page: an address on the phone
 * itself (127.0.0.1), as Google wants it for installed apps. Only this phone can reach it, and
 * what arrives is of use only to the engine, which holds the other half (PKCE).
 */
object GoogleReturn {
    /** The address the browser came back with, until the page that waits for it takes it. */
    var address by mutableStateOf<String?>(null)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var socket: ServerSocket? = null
    private const val MINUTES = 15

    /** Starts listening (for one return, 15 minutes at most) and gives the port. */
    suspend fun wait(): Int = withContext(Dispatchers.IO) {
        socket?.close()
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).apply { soTimeout = MINUTES * 60_000 }
        socket = server
        scope.launch { runCatching { listen(server) }; server.close() }
        server.localPort
    }

    private fun listen(server: ServerSocket) {
        while (true) {
            val path = server.accept().use { client ->
                client.soTimeout = 5_000
                // "GET /?state=…&code=… HTTP/1.1" (a browser also asks for /favicon.ico).
                // (All of what it asks is read, or closing would cut the answer off.)
                val asked = runCatching { client.getInputStream().bufferedReader().lineSequence().takeWhile { it.isNotEmpty() }.take(100).toList() }
                val path = asked.getOrNull()?.firstOrNull()?.split(' ')?.getOrNull(1).orEmpty()
                val said = if (isReturn(path)) "Now go back to I.R.I.S." else "There is nothing here."
                val page = "<!doctype html><meta charset=utf-8><meta name=viewport content=\"width=device-width\"><title>I.R.I.S.</title>" +
                    "<body style=\"font:20px sans-serif;padding:3em 1em;text-align:center\">$said"
                runCatching {
                    client.getOutputStream().write(
                        "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n$page".toByteArray(),
                    )
                }
                path
            }
            if (isReturn(path)) {
                address = "http://127.0.0.1:${server.localPort}$path"
                return
            }
        }
    }

    fun isReturn(path: String) = "state=" in path && ("code=" in path || "error=" in path)
}
