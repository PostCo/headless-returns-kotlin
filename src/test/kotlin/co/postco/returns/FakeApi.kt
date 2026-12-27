package co.postco.returns

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.serialization.json.Json

data class Sent(val method: String, val path: String, val headers: Map<String, String>, val body: String)

const val DROP = 0

private data class Reply(val status: Int, val body: String, val headers: Map<String, String>, val delayMillis: Long)

class FakeApi : AutoCloseable {
    val sent = mutableListOf<Sent>()
    private val replies = ConcurrentLinkedQueue<Reply>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    init {
        server.createContext("/") { exchange ->
            val body = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
            val headers = exchange.requestHeaders.entries.associate { it.key.lowercase() to it.value.first() }
            sent += Sent(exchange.requestMethod, exchange.requestURI.toString(), headers, body)
            val reply = replies.poll() ?: Reply(500, "", emptyMap(), 0)
            Thread.sleep(reply.delayMillis)
            reply.headers.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
            if (reply.status == DROP) return@createContext exchange.close()
            val bytes = reply.body.toByteArray()
            exchange.sendResponseHeaders(reply.status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    val url = "http://127.0.0.1:${server.address.port}"

    val client = client(5_000)

    fun client(timeoutMillis: Int) =
        PostCoReturns(url, "pk_test_key", "https://returns.example.com", timeoutMillis, true)

    fun reply(status: Int, body: String, headers: Map<String, String> = emptyMap(), delayMillis: Long = 0) {
        replies += Reply(status, body, headers, delayMillis)
    }

    fun answer(fixture: String, status: Int = 200) = reply(status, fixture(fixture))

    override fun close() = server.stop(0)
}

fun fixture(name: String): String {
    val text = checkNotNull(FakeApi::class.java.getResource("/fixtures/$name.json")).readText()
    return Json.parseToJsonElement(text).toString()
}
