@file:Suppress("unused")

package co.postco.returns

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** Words this version doesn't know decode as `UNKNOWN`. */
internal abstract class WireEnum<E : Enum<E>>(
    name: String,
    private val values: Array<E>,
    private val unknown: E,
) : KSerializer<E> {
    override val descriptor = PrimitiveSerialDescriptor("co.postco.returns.$name", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): E {
        val word = decoder.decodeString()
        return values.firstOrNull { it.name.lowercase() == word } ?: unknown
    }

    override fun serialize(encoder: Encoder, value: E) = encoder.encodeString(value.name.lowercase())
}

/** An answer that can say what comes next. Pass it to [PostCoReturns.nextStep]. */
public sealed interface Answered {
    public val nextAction: NextAction

    /** True when this answer needs something only the web return center does. */
    public val needsReturnCenter: Boolean get() = false

    /** What this answer asks the app to send. */
    public val asked: List<RequiredInput> get() = emptyList()
}

@Serializable
public data class NextAction(
    val kind: String,
    val step: String? = null,
    val stage: Int? = null,
    val code: String? = null,
    val method: String? = null,
    val mode: String? = null,
    val itemId: String? = null,
    val shippingMethodId: String? = null,
    val quoteFingerprint: String? = null,
    /** `exchange_address` means [SubmitRequest.confirmAddress] must be true. */
    val confirmations: List<String> = emptyList(),
)

@Serializable
public data class Money(val cents: Long, val currency: String)

@Serializable(with = ReturnStateSerializer::class)
public enum class ReturnState {
    DRAFT, PENDING_REVIEW, APPROVED, RECEIVED, RESOLVING, PAYMENT_DUE, RESOLVED, REJECTED, CANCELLED, UNKNOWN,
}

internal object ReturnStateSerializer :
    WireEnum<ReturnState>("ReturnState", ReturnState.entries.toTypedArray(), ReturnState.UNKNOWN)

@Serializable
public data class Counts(val items: Int = 0, val refunds: Int = 0, val exchanges: Int = 0)

@Serializable
public data class Return(
    val id: String,
    val revision: String,
    val state: ReturnState,
    val orderName: String,
    override val nextAction: NextAction,
    val awaitingPayment: Boolean = false,
    val counts: Counts = Counts(),
    val canCancel: Boolean = false,
) : Answered

@Serializable
public data class Configuration(
    val available: Boolean,
    val defaultLocale: String,
    val supportedLocales: List<String>,
    val operations: List<String>,
    val returnPolicyLink: String? = null,
    val landingPageDisclaimer: String? = null,
)

@Serializable
internal data class ConfigurationResponse(val configuration: Configuration)

@Serializable
internal data class SessionCredential(val token: String, val expiresAt: String) {
    override fun toString(): String = "SessionCredential"
}

@Serializable
internal data class OrderName(val name: String)

@Serializable
internal data class LookupResponse(
    val session: SessionCredential,
    val order: OrderName,
    val conflict: String? = null,
    val `return`: Return? = null,
)

@Serializable
internal data class StartReturnRequest(val localeCode: String? = null, val fallbackCountryCode: String? = null)

@Serializable
internal data class StartReturnResponse(val session: SessionCredential, val `return`: Return)

public data class StartedReturn(val `return`: Return, val created: Boolean) : Answered {
    override val nextAction: NextAction get() = `return`.nextAction
}

@Serializable
public data class HistoryEntry(
    val id: String,
    val state: ReturnState,
    val submittedAt: String? = null,
    val awaitingPayment: Boolean = false,
    val counts: Counts = Counts(),
)

@Serializable
public data class ReturnHistory(val returns: List<HistoryEntry>, val canStartAnother: Boolean)

@Serializable(with = PaymentStatusSerializer::class)
public enum class PaymentStatus { SETUP_REQUIRED, SETUP_PENDING, PAYMENT_REQUIRED, PAYMENT_PENDING, PAID, UNKNOWN }

internal object PaymentStatusSerializer :
    WireEnum<PaymentStatus>("PaymentStatus", PaymentStatus.entries.toTypedArray(), PaymentStatus.UNKNOWN)

@Serializable
public data class Payment(
    val status: PaymentStatus,
    /** `card` or `invoice`. */
    val kind: String,
    val amount: Money? = null,
)

@Serializable
public data class Shipment(val kind: String, val status: String)

@Serializable
public data class Progress(val timestamps: Map<String, String> = emptyMap(), val shipment: Shipment? = null)

@Serializable
public data class ReturnStatus(
    val `return`: Return,
    val progress: Progress? = null,
    val payment: Payment? = null,
) : Answered {
    override val nextAction: NextAction get() = `return`.nextAction
    override val needsReturnCenter: Boolean
        get() = payment?.status == PaymentStatus.SETUP_REQUIRED || payment?.status == PaymentStatus.PAYMENT_REQUIRED
}

@Serializable
internal data class RevisionRequest(val revision: String)

@Serializable(with = CancellationStatusSerializer::class)
public enum class CancellationStatus {
    CANCELLED, ALREADY_CANCELLED, STALE, UNAVAILABLE, HOSTED_CONTINUATION, UNKNOWN,
}

internal object CancellationStatusSerializer : WireEnum<CancellationStatus>(
    "CancellationStatus",
    CancellationStatus.entries.toTypedArray(),
    CancellationStatus.UNKNOWN,
)

@Serializable
public data class Cancellation(val status: CancellationStatus, val nextAction: NextAction, val code: String? = null)

@Serializable
public data class CancellationResult(val `return`: Return, val cancellation: Cancellation) : Answered {
    override val nextAction: NextAction get() = cancellation.nextAction
    override val needsReturnCenter: Boolean get() = cancellation.status == CancellationStatus.HOSTED_CONTINUATION
}
