package com.example.server

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight localhost-only (127.0.0.1) HTTP bridge server protected by a Bearer auth token.
 * Default OFF — opt-in for laptop testing or connecting external coding agents (like Claude Code).
 */
class LocalAgentServer(
    private val port: Int = DEFAULT_PORT,
    private val authTokenProvider: () -> String,
    private val statusProvider: () -> JSONObject,
    private val treeProvider: (full: Boolean) -> JSONObject,
    private val actionHandler: (JSONObject) -> JSONObject
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()

    fun isRunning(): Boolean = running.get()

    fun start(): Boolean {
        if (!running.compareAndSet(false, true)) return true
        return runCatching {
            val socket = ServerSocket(port, 8, InetAddress.getByName("127.0.0.1"))
            serverSocket = socket
            executor.execute {
                while (running.get() && !socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    executor.execute { handleClient(client) }
                }
            }
            true
        }.getOrElse {
            running.set(false)
            false
        }
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 5_000
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0).orEmpty().uppercase()
            val path = parts.getOrNull(1).orEmpty()

            val headers = mutableMapOf<String, String>()
            var line: String?
            while (reader.readLine().also { line = it } != null && !line.isNullOrEmpty()) {
                val idx = line!!.indexOf(':')
                if (idx > 0) headers[line!!.substring(0, idx).trim().lowercase()] = line!!.substring(idx + 1).trim()
            }
            val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 65_536) ?: 0
            val bodyChars = if (contentLength > 0) {
                val buf = CharArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val r = reader.read(buf, read, contentLength - read)
                    if (r <= 0) break
                    read += r
                }
                String(buf, 0, read)
            } else ""

            val expected = authTokenProvider()
            val authHeader = headers["authorization"].orEmpty()
            val (code, payload) = routeRequest(method, path, authHeader, expected, bodyChars)
            val respBytes = payload.toString().toByteArray(Charsets.UTF_8)
            val statusText = when (code) {
                200 -> "OK"
                401 -> "Unauthorized"
                404 -> "Not Found"
                else -> "Bad Request"
            }
            val out = s.getOutputStream()
            val hdr = "HTTP/1.1 $code $statusText\r\n" +
                "Content-Type: application/json\r\n" +
                "Content-Length: ${respBytes.size}\r\n" +
                "Connection: close\r\n\r\n"
            out.write(hdr.toByteArray(Charsets.UTF_8))
            out.write(respBytes)
            out.flush()
        }
    }

    internal fun routeRequest(
        method: String,
        path: String,
        authHeader: String,
        expectedToken: String,
        body: String
    ): Pair<Int, JSONObject> {
        if (!verifyBearerToken(authHeader, expectedToken)) {
            return 401 to JSONObject().put("error", "unauthorized")
        }
        val cleanPath = path.substringBefore('?')
        return when {
            method == "GET" && cleanPath == "/status" -> 200 to statusProvider()
            method == "GET" && cleanPath == "/tree" -> {
                val full = path.contains("full=true")
                200 to treeProvider(full)
            }
            method == "POST" && cleanPath == "/action" -> {
                val json = runCatching { JSONObject(body.ifBlank { "{}" }) }.getOrNull()
                    ?: return 400 to JSONObject().put("error", "invalid_json")
                200 to actionHandler(json)
            }
            else -> 404 to JSONObject().put("error", "not_found")
        }
    }

    companion object {
        const val DEFAULT_PORT = 8765

        fun generateToken(): String {
            val bytes = ByteArray(24)
            SecureRandom().nextBytes(bytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }

        fun verifyBearerToken(authHeader: String, expectedToken: String): Boolean {
            if (expectedToken.length < 12) return false
            val prefix = "Bearer "
            if (!authHeader.startsWith(prefix, ignoreCase = false)) return false
            val provided = authHeader.removePrefix(prefix).trim()
            if (provided.length != expectedToken.length) return false
            // Constant-time compare
            var diff = 0
            for (i in expectedToken.indices) {
                diff = diff or (expectedToken[i].code xor provided[i].code)
            }
            return diff == 0
        }
    }
}
