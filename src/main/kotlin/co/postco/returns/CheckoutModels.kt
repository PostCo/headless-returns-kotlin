package co.postco.returns

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** The API treats a left-out `address2` as "keep it" and an explicit null as "clear it". */
@Serializable(with = SecondLineSerializer::class)
public sealed interface SecondLine {
    public data object Keep : SecondLine

    public data object Clear : SecondLine

    public data class Value(val line: String) : SecondLine {
        override fun toString(): String = "Value"
    }
}

internal object SecondLineSerializer : KSerializer<SecondLine> {
    override val descriptor = PrimitiveSerialDescriptor("co.postco.returns.SecondLine", PrimitiveKind.STRING)

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    override fun serialize(encoder: Encoder, value: SecondLine) = when (value) {
        is SecondLine.Value -> encoder.encodeString(value.line)
        SecondLine.Clear, SecondLine.Keep -> encoder.encodeNull()
    }

    override fun deserialize(decoder: Decoder): SecondLine = SecondLine.Value(decoder.decodeString())
}

/** A corrected return address. A null [province] keeps the saved one. */
@Serializable
public data class AddressCorrection(
    val address1: String,
    val city: String,
    val zip: String,
    val province: String? = null,
    val address2: SecondLine = SecondLine.Keep,
) {
    override fun toString(): String = "AddressCorrection"
}

@Serializable
internal data class ShippingRequest(
    val revision: String,
    val addressFingerprint: String? = null,
    val fromAddress: AddressCorrection? = null,
)

@Serializable
public data class Address(
    val address1: String? = null,
    val address2: String? = null,
    val city: String? = null,
    val province: String? = null,
    val zip: String? = null,
    val country: String? = null,
    val countryCode: String? = null,
    val firstName: String? = null,
    val lastName: String? = null,
    val phone: String? = null,
    val email: String? = null,
) {
    override fun toString(): String = "Address"
}

@Serializable
public data class ShippingMethod(
    val id: String,
    val kind: String,
    val title: String,
    val selected: Boolean,
    val supportsReplacementAddress: Boolean,
    /** Send these in [QuoteRequest.contact]: `first_name`, `last_name`, `email`, `phone`. */
    val requiredContactFields: List<String>,
    val description: String? = null,
    val courierName: String? = null,
    val fee: Money? = null,
    val feeLabel: String? = null,
    val storeListUrl: String? = null,
)

@Serializable(with = ShippingStatusSerializer::class)
public enum class ShippingStatus { READY, BLOCKED, HOSTED_CONTINUATION, UNKNOWN }

internal object ShippingStatusSerializer :
    WireEnum<ShippingStatus>("ShippingStatus", ShippingStatus.entries.toTypedArray(), ShippingStatus.UNKNOWN)

@Serializable
public data class Shipping(
    val status: ShippingStatus,
    val nextAction: NextAction,
    val code: String? = null,
    val methods: List<ShippingMethod> = emptyList(),
    val selectedShippingMethodId: String? = null,
    val fromAddress: Address? = null,
    val addressFingerprint: String? = null,
    val replacementAddress: Address? = null,
    val canEditReplacementAddress: Boolean = false,
    val messages: List<String> = emptyList(),
)

@Serializable
public data class ShippingResult(val `return`: Return, val shipping: Shipping) : Answered {
    override val nextAction: NextAction get() = shipping.nextAction
    override val needsReturnCenter: Boolean get() = shipping.status == ShippingStatus.HOSTED_CONTINUATION
}

/** Only the fields the chosen method names. Leave a field null to keep the saved one. */
@Serializable
public data class Contact(
    val firstName: String? = null,
    val lastName: String? = null,
    val email: String? = null,
    val phone: String? = null,
) {
    override fun toString(): String = "Contact"
}

/** Ships the replacement elsewhere in the same country. */
@Serializable
public data class ReplacementAddress(
    val address1: String,
    val city: String,
    val province: String,
    val zip: String,
) {
    override fun toString(): String = "ReplacementAddress"
}

@Serializable
public data class QuoteRequest(
    val revision: String,
    val shippingMethodId: String,
    val exchangeShipping: String? = null,
    val contact: Contact? = null,
    val replacementAddress: ReplacementAddress? = null,
    /** Only `true` or null. Don't send it with [replacementAddress]. */
    val useReturnAddress: Boolean? = null,
)

@Serializable
public data class NamedAmount(val name: String, val amount: Money)

@Serializable
public data class Refund(val destination: String, val amount: Money, val title: String? = null)

@Serializable
public data class Balance(val direction: String, val amount: Money)

@Serializable
public data class PaymentTerms(
    val neededNow: Boolean,
    val timing: String,
    val amount: Money? = null,
    /** `invoice_later` means nothing is due now and an invoice follows. */
    val action: String? = null,
)

@Serializable
public data class ShippingRate(val name: String, val price: Money)

/** How an exchange's replacement is shipped. */
@Serializable
public data class ReplacementShipping(
    /** Send one [ShippingRate.name] as [QuoteRequest.exchangeShipping] to change it. */
    val options: List<ShippingRate> = emptyList(),
    val selected: ShippingRate? = null,
    /** Show [address] and get a yes before sending [SubmitRequest.confirmAddress]. */
    val requiresAddressConfirmation: Boolean = false,
    val address: Address? = null,
)

/** Show these amounts as sent. [fingerprint] goes into [SubmitRequest.quoteFingerprint]. */
@Serializable
public data class Quote(
    val currency: String,
    val fingerprint: String,
    val adjustments: List<NamedAmount>,
    val fees: List<NamedAmount>,
    val refunds: List<Refund>,
    val balance: Balance,
    val payment: PaymentTerms,
    val items: List<QuoteLine> = emptyList(),
    val includedTax: Money? = null,
    val replacementShipping: ReplacementShipping? = null,
)

@Serializable
public data class QuoteMethod(val name: String? = null, val kind: String? = null)

@Serializable
public data class QuoteReplacement(val name: String? = null, val amount: Money? = null)

@Serializable
public data class QuoteLine(
    val method: QuoteMethod,
    val credit: Money,
    val name: String? = null,
    val replacements: List<QuoteReplacement> = emptyList(),
)

@Serializable(with = QuoteStatusSerializer::class)
public enum class QuoteStatus { READY, PAYMENT_REQUIRED, HOSTED_CONTINUATION, INPUT_REQUIRED, BLOCKED, UNKNOWN }

internal object QuoteStatusSerializer :
    WireEnum<QuoteStatus>("QuoteStatus", QuoteStatus.entries.toTypedArray(), QuoteStatus.UNKNOWN)

@Serializable
public data class QuoteOutcome(
    val status: QuoteStatus,
    val nextAction: NextAction,
    val code: String? = null,
    val quote: Quote? = null,
    val inputs: List<RequiredInput> = emptyList(),
    val messages: List<String> = emptyList(),
)

@Serializable
public data class QuoteResult(val `return`: Return, val quote: QuoteOutcome) : Answered {
    override val nextAction: NextAction get() = quote.nextAction
    override val needsReturnCenter: Boolean
        get() = quote.status == QuoteStatus.PAYMENT_REQUIRED || quote.status == QuoteStatus.HOSTED_CONTINUATION
    override val asked: List<RequiredInput> get() = quote.inputs
}

@Serializable
public data class SubmitRequest(
    val revision: String,
    val shippingMethodId: String,
    val quoteFingerprint: String,
    val exchangeShipping: String? = null,
    val confirmAddress: Boolean? = null,
)

@Serializable(with = SubmissionStatusSerializer::class)
public enum class SubmissionStatus {
    SUBMITTED, ALREADY_SUBMITTED, STALE, BLOCKED, INPUT_REQUIRED, PAYMENT_REQUIRED, HOSTED_CONTINUATION, UNKNOWN,
}

internal object SubmissionStatusSerializer : WireEnum<SubmissionStatus>(
    "SubmissionStatus",
    SubmissionStatus.entries.toTypedArray(),
    SubmissionStatus.UNKNOWN,
)

/** On `STALE` with code `quote_changed`, show [quote] and ask the customer again. */
@Serializable
public data class Submission(
    val status: SubmissionStatus,
    val nextAction: NextAction,
    val code: String? = null,
    val quote: Quote? = null,
    val inputs: List<RequiredInput> = emptyList(),
    val messages: List<String> = emptyList(),
    /** The replacement address to confirm, on code `confirm_exchange_address`. */
    val address: Address? = null,
)

@Serializable
public data class SubmissionResult(val `return`: Return, val submission: Submission) : Answered {
    override val nextAction: NextAction get() = submission.nextAction
    override val needsReturnCenter: Boolean
        get() = submission.status == SubmissionStatus.PAYMENT_REQUIRED ||
            submission.status == SubmissionStatus.HOSTED_CONTINUATION
    override val asked: List<RequiredInput> get() = submission.inputs
}
