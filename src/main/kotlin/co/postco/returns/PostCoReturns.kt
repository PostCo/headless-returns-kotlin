package co.postco.returns

import java.net.URI
import kotlinx.serialization.Serializable

/**
 * PostCo headless returns for one store, using the store's public app key.
 *
 * @param baseUrl the API address PostCo gives you, such as `https://api.example.com`.
 * @param publicAppKey the `pk_` key. Never put the secret server key in an app.
 * @param returnCenterUrl your store's web return center, opened for steps this library can't do.
 */
public class PostCoReturns internal constructor(
    baseUrl: String,
    publicAppKey: String,
    public val returnCenterUrl: String,
    timeoutMillis: Int,
    allowLoopbackHttp: Boolean,
) {
    public constructor(
        baseUrl: String,
        publicAppKey: String,
        returnCenterUrl: String,
        timeoutMillis: Int = 30_000,
    ) : this(baseUrl, publicAppKey, returnCenterUrl, timeoutMillis, false)

    private val transport: Transport

    init {
        require(publicAppKey.startsWith("pk_") && isHeaderSafe(publicAppKey)) {
            "publicAppKey must be the pk_ app key"
        }
        require(timeoutMillis > 0) { "timeoutMillis must be positive" }
        requireSecureUrl(returnCenterUrl, "returnCenterUrl", allowLoopbackHttp = false, allowQuery = true)
        requireSecureUrl(baseUrl, "baseUrl", allowLoopbackHttp, allowQuery = false)
        val root = baseUrl.trimEnd('/').removeSuffix("/headless/v1")
        transport = Transport("$root/headless/v1", publicAppKey, timeoutMillis)
    }

    /** Read once when the returns screen opens. */
    public suspend fun configuration(): Configuration =
        transport.get("/configuration", ConfigurationResponse.serializer()).configuration

    /** Creates nothing. The session lasts 30 minutes; look the order up again when it ends. */
    public suspend fun lookUpOrder(order: String, emailOrPhone: String): OrderLookup {
        val body = transport.encode(LookupRequest.serializer(), LookupRequest(order, emailOrPhone))
        return transport.post("/sessions", body, LookupResponse.serializer(), write = false) { found, status ->
            val session = ReturnSession(transport, found.session.checkedToken(status, write = false), found.session.expiresAt)
            OrderLookup(session, found.order.name, found.conflict, found.`return`)
        }
    }

    /** What the app should do after an answer. */
    public fun nextStep(answer: Answered): NextStep {
        val required = answer.asked.filter { it.required }
        return when {
            answer.needsReturnCenter || required.any(::unsendable) -> hosted()
            required.any { it.field == "use_return_address" } -> NextStep.UseReturnAddress
            answer is QuoteResult && answer.quote.status == QuoteStatus.BLOCKED &&
                answer.nextAction.kind == "review_quote" -> NextStep.ChangeReplacementAddress
            else -> stepFor(answer.nextAction)
        }
    }

    private fun unsendable(input: RequiredInput): Boolean = input.field !in SENDABLE_INPUTS ||
        (input.field == "method" && input.choices.isNotEmpty() && input.choices.none { it in SAVABLE_METHODS })

    /** What the app should do after a refusal. */
    public fun nextStep(error: PostCoReturnsException): NextStep = when {
        error.code == "invalid_session" -> NextStep.LookUpAgain
        error.status == 403 || error.code in WEB_ONLY_ERRORS -> hosted()
        error.nextAction != null -> stepFor(error.nextAction)
        error.writeMayHaveHappened -> NextStep.ViewStatus()
        else -> NextStep.ShowError(error.retryAfterSeconds)
    }

    private fun hosted(): NextStep = NextStep.HostedReturnCenter(returnCenterUrl)

    private fun stepFor(action: NextAction): NextStep = when (action.kind) {
        "edit_from_address" -> NextStep.CorrectAddress
        "unavailable" -> NextStep.ContactStore
        "view_status" -> NextStep.ViewStatus()
        "choose_replacement" ->
            if (action.method == null || action.method == "same_product") {
                NextStep.InApp(Step.CHOOSE_REPLACEMENT, action)
            } else {
                hosted()
            }
        in WEB_ONLY_KINDS -> hosted()
        else -> Step.entries.firstOrNull { it.name.lowercase() == action.kind }
            ?.let { NextStep.InApp(it, action) }
            ?: NextStep.ViewStatus(returnCenterUrl)
    }
}

private val WEB_ONLY_ERRORS =
    setOf("invalid_credential", "verification_required", "version_required", "version_not_supported")

private val WEB_ONLY_KINDS = setOf(
    "continue_in_hosted_portal", "continue_in_withdrawal_portal", "provide_images", "open_store", "validate_cart",
    "quote_exchange", "save_exchange", "edit_cart", "setup_card", "finish_payment", "pay_balance", "open_checkout",
)

internal val KNOWN_KINDS: Set<String> by lazy {
    WEB_ONLY_KINDS + Step.entries.map { it.name.lowercase() } + "edit_from_address" + "unavailable" + "view_status"
}

private val SENDABLE_INPUTS = setOf(
    "answer", "reason", "note", "method", "variant_id", "shipping_method_id", "exchange_shipping",
    "use_return_address", "quote_fingerprint", "confirm_address",
)

/** A step the app does itself, with this library. */
public enum class Step {
    ANSWER_QUESTIONS, CHOOSE_EXCHANGE_SHIPPING, CHOOSE_ITEMS, CHOOSE_METHOD, CHOOSE_REASON, CHOOSE_REPLACEMENT,
    CHOOSE_SHIPPING_METHOD, FINISH_ITEM, PROVIDE_NOTE, RELOAD_ITEM, RELOAD_ITEMS, RELOAD_RETURN, REVIEW_ITEMS,
    REVIEW_QUOTE, SAVE_SELECTION, SUBMIT_RETURN,
}

public sealed interface NextStep {
    public data class InApp(val step: Step, val action: NextAction) : NextStep

    /** Let the customer fix the return address, then call [ReturnSession.correctAddress]. */
    public data object CorrectAddress : NextStep

    /** Ask the customer, then quote again with [QuoteRequest.useReturnAddress] and no replacement address. */
    public data object UseReturnAddress : NextStep

    /** The quote was refused. Change or drop [QuoteRequest.replacementAddress] before quoting again. */
    public data object ChangeReplacementAddress : NextStep

    /** [returnCenterUrl] is set when this library doesn't know the step, so offer that link too. */
    public data class ViewStatus(val returnCenterUrl: String? = null) : NextStep

    public data class HostedReturnCenter(val url: String) : NextStep

    public data object ContactStore : NextStep

    public data object LookUpAgain : NextStep

    public data class ShowError(val retryAfterSeconds: Int?) : NextStep
}

public data class OrderLookup(
    val session: ReturnSession,
    val orderName: String,
    /** `eu_withdrawal` when the order already has a withdrawal; finish that in the web return center. */
    val conflict: String?,
    val existingReturn: Return?,
)

@Serializable
internal data class LookupRequest(val order: String, val emailOrPhone: String) {
    override fun toString(): String = "LookupRequest"
}

private fun requireSecureUrl(value: String, name: String, allowLoopbackHttp: Boolean, allowQuery: Boolean) {
    val uri = runCatching { URI(value) }.getOrNull()
    val secure = uri != null && uri.host != null &&
        (uri.scheme == "https" || (allowLoopbackHttp && uri.scheme == "http" && uri.host == "127.0.0.1"))
    require(secure && uri?.userInfo == null && uri?.fragment == null && (allowQuery || uri?.query == null)) {
        "$name must be an https URL without credentials"
    }
}

internal fun isHeaderSafe(value: String): Boolean = value.isNotEmpty() && value.all { it.code in 0x21..0x7e }
