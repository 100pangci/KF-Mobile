package app.kf.site

import io.ktor.client.request.*
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.*

class AndroidForumClientTest {
    /** Exercise the real Ktor/OkHttp retry layer without a forum account or an internet connection. */
    @Test fun noReplaysOnRedirectDisconnectTimeoutOrImmediateServiceRetry() = runBlocking {
        androidForumClient().use { client ->
            for (method in listOf(HttpMethod.Get, HttpMethod.Post)) {
                for (status in listOf(302, 307, 408, 503, 0)) {
                    ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { server ->
                        val attempts = AtomicInteger()
                        val worker = thread(isDaemon = true) {
                            while (!server.isClosed) {
                                val socket = try { server.accept() } catch (_: SocketException) { break }
                                socket.use {
                                    it.soTimeout = 5_000
                                    val input = it.getInputStream().bufferedReader(Charsets.US_ASCII)
                                    val headers = generateSequence { input.readLine() }.takeWhile(String::isNotEmpty).toList()
                                    val length = headers.singleOrNull { h -> h.startsWith("Content-Length:", true) }
                                        ?.substringAfter(':')?.trim()?.toInt() ?: 0
                                    repeat(length) { check(input.read() >= 0) }
                                    val code = if (attempts.incrementAndGet() == 1) status else 200
                                    if (code != 0) {
                                        val response = "HTTP/1.1 $code Fixture\r\nLocation: /next\r\nRetry-After: 00\r\n" +
                                            "Content-Length: 2\r\nConnection: close\r\n\r\nok"
                                        it.getOutputStream().write(response.toByteArray())
                                    }
                                }
                            }
                        }
                        try {
                            suspend fun exchange(): Int {
                                val result = client.request("http://127.0.0.1:${server.localPort}/action") {
                                    this.method = method
                                    if (method == HttpMethod.Post) setBody("test".toByteArray())
                                }
                                assertEquals("ok", result.bodyAsText())
                                return result.status.value
                            }
                            if (status == 0) assertFailsWith<IOException> { exchange() } else assertEquals(status, exchange())
                            assertEquals(1, attempts.get(), "$method $status")
                        } finally {
                            server.close()
                            worker.join(6_000)
                            assertFalse(worker.isAlive)
                        }
                    }
                }
            }
        }
    }
}
