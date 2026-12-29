package co.postco.returns

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.DeserializationStrategy
import okhttp3.Response

/** Every failed call. It carries no key, session token, contact, address, order name or API message text. */
public class PostCoReturnsException internal constructor(
    /** The API's `error.code`, or `timeout`, `network_error`, `bad_response`, `unknown`. Branch on this. */
    public val code: String,
    public val status: Int? = null,
    public val type: String? = null,
    public val retryAfterSeconds: Int? = null,
    public val requestId: String? = null,
    public val param: String? = null,
    public val reason: String? = null,
    public val nextAction: NextAction? = null,
    /** The return's revision now, on `stale_revision`. Show the customer what changed before using it. */
    public val currentRevision: String? = null,
    public val currentState: ReturnState? = null,
    /** A write got no clear answer. Read the return before doing anything else. */
    public val writeMayHaveHappened: Boolean = false,
) : Exception("PostCo returns request failed: $code" + (status?.let { " (HTTP $it)" } ?: ""))

private val REQUEST_ID = Regex("[A-Za-z0-9_.-]{1,128}")

internal fun refusal(response: Response, write: Boolean): PostCoReturnsException {
    val status = response.code
    val body = runCatching {
        val text = response.body?.let { readCapped(it) }.orEmpty()
        (wireJson.parseToJsonElement(text) as JsonObject)["error"] as JsonObject
    }.getOrNull()

    fun text(key: String): String? = (body?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    fun <T> decode(type: DeserializationStrategy<T>, element: JsonElement?): T? =
        element?.let { runCatching { wireJson.decodeFromJsonElement(type, it) }.getOrNull() }

    val current = decode(Return.serializer(), body?.get("return"))

    return PostCoReturnsException(
        code = text("code")?.asWord() ?: if (status in 300..399) "unexpected_redirect" else "unknown",
        status = status,
        type = text("type")?.asWord(),
        retryAfterSeconds = response.header("Retry-After")?.toIntOrNull()?.takeIf { it >= 0 },
        requestId = response.header("X-Request-Id")?.takeIf(REQUEST_ID::matches),
        param = text("param")?.asParam(),
        reason = text("reason")?.asWord(),
        nextAction = decode(NextAction.serializer(), body?.get("next_action"))?.sanitized(),
        currentRevision = current?.revision?.asRevision(),
        currentState = current?.state,
        // 408 and 499 mean the other side gave up waiting, which says nothing about the write.
        writeMayHaveHappened = write && (status !in 400..499 || status == 408 || status == 499),
    )
}
