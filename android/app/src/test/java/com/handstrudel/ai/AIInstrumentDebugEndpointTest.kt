package com.handstrudel.ai

import com.handstrudel.app.InMemoryPrefsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.util.Collections

/**
 * The debug-only loopback endpoint (iOS `SupabaseEndpoint.live` with
 * `HANDSTRUDEL_AI_INSTRUMENT_BASE_URL` / `_TOKEN`) and the process scope's exception handler.
 * The "function" here is a one-request socket server on 127.0.0.1 inside the test; nothing leaves the machine.
 */
class AIInstrumentDebugEndpointTest {
    private fun settings(vararg values: Pair<String, String>) = AIInstrumentSettings(InMemoryPrefsStore(mutableMapOf(*values)))

    @Test
    fun testOnlyDebugBuildsAndOnlyLoopback() {
        val base = AIInstrumentSettings.DEBUG_BASE_URL_KEY
        val token = AIInstrumentSettings.DEBUG_TOKEN_KEY
        val stored = settings(base to "http://127.0.0.1:54321", token to "fixture-token")
        assertEquals(AIInstrumentDebugEndpoint("http://127.0.0.1:54321", "fixture-token"), stored.debugEndpoint(debug = true))
        assertNull("release builds never read it", stored.debugEndpoint(debug = false))
        assertNull("nothing stored", settings().debugEndpoint(debug = true))
        assertNull("not loopback", settings(base to "https://example.supabase.co").debugEndpoint(debug = true))
        assertNull("localhost is not 127.0.0.1 (as on iOS)", settings(base to "http://localhost:54321").debugEndpoint(debug = true))
        assertNull("garbled", settings(base to "::not a url").debugEndpoint(debug = true))
        assertEquals("no token: signed out", AIInstrumentDebugEndpoint("http://127.0.0.1:1", null),
            settings(base to "http://127.0.0.1:1").debugEndpoint(debug = true))
    }

    @Test
    fun testWithoutATokenTheLoopbackClientAsksToSignIn() = runBlocking {
        val client = AIInstrumentClient.live(settings(AIInstrumentSettings.DEBUG_BASE_URL_KEY to "http://127.0.0.1:1"), debug = true)
        assertSame(AIInstrumentError.SignInRequired, client.generate(AIInstrumentRequest("glow")).exceptionOrNull())
    }

    @Test
    fun testTheLoopbackClientCallsTheMock() = runBlocking {
        val seen = Collections.synchronizedList(mutableListOf<Map<String, String?>>())
        // A one-request HTTP/1.1 server on 127.0.0.1 (the JDK's HttpServer is not on Android's
        // test classpath).
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val worker = thread {
            server.accept().use { socket ->
                val input = BufferedInputStream(socket.getInputStream())
                fun line(): String {
                    val out = ByteArrayOutputStream()
                    while (true) {
                        val b = input.read()
                        if (b == -1 || b == '\n'.code) break
                        if (b != '\r'.code) out.write(b)
                    }
                    return out.toString(Charsets.UTF_8.name())
                }
                val requestLine = line()
                val headers = generateSequence { line().takeIf { it.isNotEmpty() } }
                    .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
                val length = headers["content-length"]?.toInt() ?: 0
                val body = ByteArray(length).also { var read = 0; while (read < length) read += input.read(it, read, length - read) }
                seen += mapOf(
                    "method" to requestLine.substringBefore(' '),
                    "path" to requestLine.split(' ')[1],
                    "apikey" to headers["apikey"],
                    "authorization" to headers["authorization"],
                    "body" to body.toString(Charsets.UTF_8),
                )
                val bytes = AIFixtures.response(remaining = 3).toByteArray(Charsets.UTF_8)
                val out = socket.getOutputStream()
                out.write(
                    ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\n" +
                        "Connection: close\r\n\r\n").toByteArray(Charsets.UTF_8),
                )
                out.write(bytes)
                out.flush()
            }
        }
        try {
            val client = AIInstrumentClient.live(
                settings(
                    AIInstrumentSettings.DEBUG_BASE_URL_KEY to "http://127.0.0.1:${server.localPort}",
                    AIInstrumentSettings.DEBUG_TOKEN_KEY to "fixture-token",
                ),
                debug = true,
            )
            val generated = client.generate(AIInstrumentRequest("glow")).getOrThrow()
            assertEquals(AIFixtures.ID, generated.spec.id)
            assertEquals(3, generated.quotaRemaining)
            val request = seen.single()
            assertEquals("POST", request["method"])
            assertEquals("/functions/v1/generate-instrument", request["path"])
            assertEquals(AIInstrumentClient.DEBUG_ANON_KEY, request["apikey"])
            assertEquals("Bearer fixture-token", request["authorization"])
            assertEquals("""{"prompt":"glow"}""", request["body"])
        } finally {
            server.close()
            worker.join(5_000)
        }
    }

    @Test
    fun testTheScopeHandlerCatchesAnUnexpectedThrow() {
        val caught = mutableListOf<Throwable>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + AIInstruments.uncaughtHandler { caught += it })
        val boom = IllegalStateException("boom")
        scope.launch { throw boom }
        assertEquals(listOf<Throwable>(boom), caught)
        // The scope survives: a later job still runs.
        var ran = false
        scope.launch { ran = true }
        assertTrue(ran)
    }
}
