package co.postco.returns

import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNamingStrategy
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.ResponseBody
import okio.BufferedSink

private const val MAX_ANSWER_BYTES = 1_048_576L

@OptIn(ExperimentalSerializationApi::class)
internal val wireJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    namingStrategy = JsonNamingStrategy.SnakeCase
}

/** OkHttp resends some requests by itself, but never a one-shot body. */
private class OneShotJson(private val bytes: ByteArray) : RequestBody() {
    override fun contentType() = "application/json".toMediaType()

    override fun contentLength() = bytes.size.toLong()

    override fun isOneShot() = true

    override fun writeTo(sink: BufferedSink) {
        sink.write(bytes)
    }
}

internal class Transport(
    private val root: String,
    private val appKey: String,
    timeoutMillis: Int,
) {
    private val http = OkHttpClient.Builder()
        .callTimeout(timeoutMillis.toLong(), TimeUnit.MILLISECONDS)
        .connectTimeout(timeoutMillis.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(timeoutMillis.toLong(), TimeUnit.MILLISECONDS)
        .writeTimeout(timeoutMillis.toLong(), TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    fun <B> encode(type: KSerializer<B>, body: B): ByteArray =
        wireJson.encodeToString(type, body).toByteArray(Charsets.UTF_8)

    suspend fun <T> get(path: String, answer: KSerializer<T>, session: String? = null): T =
        send(path, null, answer, session, write = false) { decoded, _ -> decoded }

    suspend fun <T, R> post(
        path: String,
        body: ByteArray,
        answer: KSerializer<T>,
        session: String? = null,
        write: Boolean = true,
        beforeCancel: (T, Int) -> R,
    ): R = send(path, body, answer, session, write, beforeCancel)

    private suspend fun <T, R> send(
        path: String,
        body: ByteArray?,
        answer: KSerializer<T>,
        session: String?,
        write: Boolean,
        beforeCancel: (T, Int) -> R,
    ): R = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(root + path)
            .header("Authorization", "Bearer $appKey")
            .header("X-Headless-Version", "2027-01-01")
            .header("Accept", "application/json")
        session?.let { request.header("X-Headless-Session", it) }
        body?.let { request.post(OneShotJson(it)) }
        try {
            http.newCall(request.build()).execute().use { response ->
                val status = response.code
                if (!response.isSuccessful) throw refusal(response, write)
                val text = response.body?.let(::readCapped) ?: throw badResponse(status, write)
                val decoded = try {
                    wireJson.decodeFromString(answer, text)
                } catch (_: IllegalArgumentException) {
                    throw badResponse(status, write)
                }
                beforeCancel(decoded, status)
            }
        } catch (_: InterruptedIOException) {
            throw PostCoReturnsException("timeout", writeMayHaveHappened = write)
        } catch (_: IOException) {
            throw PostCoReturnsException("network_error", writeMayHaveHappened = write)
        }
    }
}

/** Null when the body is larger than [limit]. */
internal fun readCapped(body: ResponseBody, limit: Long = MAX_ANSWER_BYTES): String? {
    val source = body.source()
    return if (source.request(limit + 1)) null else source.buffer.readUtf8()
}

internal fun badResponse(status: Int, write: Boolean): PostCoReturnsException =
    PostCoReturnsException("bad_response", status, writeMayHaveHappened = write)

internal fun SessionCredential.checkedToken(status: Int, write: Boolean): String =
    token.takeIf(::isHeaderSafe) ?: throw badResponse(status, write)
